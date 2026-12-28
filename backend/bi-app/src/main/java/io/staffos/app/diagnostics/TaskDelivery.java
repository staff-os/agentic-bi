package io.staffos.app.diagnostics;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.monitor.Channel;
import io.staffos.monitor.MonitorStore;
import io.staffos.scheduler.ReportSchedule;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 按周期审核整批是否送达，按发件项统计渠道。两种粒度不能混用。 */
@Service
public class TaskDelivery {
    private final JdbcClient db;
    private final MonitorStore monitors;
    private final Clock clock;
    private final ZoneId zone;
    private final JsonMapper json;
    private final int minutes;

    public TaskDelivery(
            JdbcClient db,
            MonitorStore monitors,
            Clock clock,
            ZoneId zone,
            JsonMapper json,
            @Value("${bi.diagnostics.delivery-minutes:15}") int minutes) {
        this.db = db;
        this.monitors = monitors;
        this.clock = clock;
        this.zone = zone;
        this.json = json;
        this.minutes = Math.clamp(minutes, 1, 1440);
    }

    public record DeliverySummary(
            Instant from,
            Instant through,
            int deliveryMinutes,
            int due,
            int eligible,
            int onTime,
            int manual,
            int waiting,
            int missed,
            int unstarted,
            int unknown,
            long backlog,
            @Nullable Long oldestSeconds,
            List<DeliveryKind> tasks,
            List<DeliveryChannelRow> channels,
            List<DeliveryBatch> recent) {}

    public record DeliveryKind(
            String kind,
            int due,
            int manual,
            int waiting,
            int missed,
            int unstarted,
            int running,
            int skipped,
            int quiet,
            int review,
            int failed,
            int partial,
            int eligible,
            int onTime,
            int late,
            int unknown) {}

    public record DeliveryChannelRow(
            String channel,
            long items,
            long accepted,
            long attempts,
            long retrying,
            long failed,
            long recovered,
            long backlog,
            @Nullable Long oldestSeconds) {}

    public record DeliveryBatch(
            String kind,
            String reference,
            Instant firedAt,
            boolean manual,
            String phase,
            String delivery,
            int requested,
            int accepted,
            int failed,
            int attempts) {}

    private record Trigger(String task, Instant at, boolean manual) {}

    private record Recurrence(String task, String kind, String cron, String zone) {}

    private static final class Batch {
        private final String kind;
        private String phase;
        private final int requested;
        private int accepted;
        private int failed;
        private int attempts;
        private final int inbox;
        private final Map<String, Integer> memberStates = new HashMap<>();
        private Instant last;
        private int pending;

        private Batch(String kind, String phase, int requested, int accepted, Instant at) {
            this.kind = kind;
            this.phase = phase;
            this.requested = requested;
            this.accepted = accepted;
            this.inbox = accepted;
            this.last = at;
        }

        private void settle(String status, int count) {
            memberStates.put(status, count);
        }

        private String settled() {
            if (memberStates.isEmpty()) {
                return "UNKNOWN";
            }
            if (memberStates.containsKey("PENDING") || memberStates.containsKey("RUNNING")) {
                return "RUNNING";
            }
            if (memberStates.size() > 1) {
                return "PARTIAL";
            }
            return memberStates.keySet().iterator().next();
        }

        private String result(Instant deadline, Instant now) {
            if ("QUIET".equals(phase) && requested == 0) {
                return "QUIET";
            }
            if ("UNKNOWN".equals(phase)) {
                return "UNKNOWN";
            }
            if (failed > 0) {
                return "FAILED";
            }
            if (pending > 0) {
                return "PENDING";
            }
            if (requested > 0
                    && requested == accepted
                    && Set.of("DELIVERED", "SENT", "TRIGGERED", "QUIET").contains(phase)) {
                return last.isAfter(deadline) ? "LATE" : "ON_TIME";
            }
            if (requested > accepted
                    && !Set.of("FAILED", "RUNNING", "WITHHELD", "SKIPPED").contains(phase)) {
                return "INCOMPLETE";
            }
            return now.isBefore(deadline) ? "OPEN" : "UNDELIVERED";
        }
    }

    private static final class Relay {
        private long items;
        private long accepted;
        private long attempts;
        private long retrying;
        private long failed;
        private long recovered;
        private long backlog;
        private @Nullable Long oldest;

        private void add(boolean sent, String state, int attemptsInRow) {
            items++;
            attempts += attemptsInRow;
            if (sent) {
                accepted++;
                if (attemptsInRow > 1) {
                    recovered++;
                }
            } else if ("FAILED".equals(state)) {
                failed++;
            } else if (attemptsInRow > 0) {
                retrying++;
            }
        }

        private DeliveryChannelRow row(Channel channel) {
            return new DeliveryChannelRow(
                    channel.name(),
                    items,
                    accepted,
                    attempts,
                    retrying,
                    failed,
                    recovered,
                    backlog,
                    oldest);
        }
    }

    /** 已领取的历史区间用当次冻结的 cron，还未领取的区间用当前游标。不会把手动任务算作补跑。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DeliverySummary read(Scope scope, int hours) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅租户管理员可查看投递诊断");
        }
        if (!Set.of(24, 72, 168).contains(hours)) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "观察窗口可选 24、72 或 168 小时");
        }
        Instant through = clock.instant();
        Instant from = through.minus(Duration.ofHours(hours));
        var window = new Window(scope.tenant(), from, through);
        window.load();
        window.members();
        window.queue();
        return window.summarize();
    }

    private final class Window {
        private static final int MAX_BATCHES = 100000;
        private final String tenant;
        private final Instant from;
        private final Instant now;
        private final Map<Trigger, Batch> batches = new LinkedHashMap<>();
        private final Map<Channel, Relay> relays = new EnumMap<>(Channel.class);
        private final Map<Trigger, Instant> holds = new HashMap<>();

        private Window(String tenant, Instant from, Instant now) {
            this.tenant = tenant;
            this.from = from;
            this.now = now;
        }

        private void load() {
            db.sql(
                            """
                            SELECT task_id,kind,fired_at,manual,first_due,cadence,zone,phase,requested,inbox,observed_at
                            FROM task_cycle WHERE tenant=? AND fired_at>=? AND fired_at<=? ORDER BY fired_at
                            """)
                    .params(tenant, Timestamp.from(from), Timestamp.from(now))
                    .query(r -> {
                        var key =
                                new Trigger(
                                        r.getString(1),
                                        r.getTimestamp(3).toInstant(),
                                        r.getBoolean(4));
                        String phase = r.getString(8);
                        if ("WAITING".equals(phase)) {
                            holds.put(key, r.getTimestamp(11).toInstant());
                            return;
                        }
                        if (!key.manual()) {
                            var cadence =
                                    new Recurrence(
                                            key.task(),
                                            r.getString(2),
                                            r.getString(6),
                                            r.getString(7));
                            fill(
                                    cadence,
                                    r.getTimestamp(5).toInstant().minusSeconds(1),
                                    key.at().minusNanos(1),
                                    false);
                        }
                        batches.put(
                                key,
                                new Batch(
                                        r.getString(2),
                                        phase,
                                        r.getInt(9),
                                        r.getInt(10),
                                        r.getTimestamp(11).toInstant()));
                        bound();
                    });
            for (var item : monitors.list(tenant)) {
                if (item.enabled()) {
                    var rule =
                            new Recurrence(
                                    item.id(),
                                    item.kind().name(),
                                    item.spec().cadence().cron(),
                                    zone.getId());
                    Instant cursor = item.lastFired() == null ? item.createdAt() : item.lastFired();
                    // 修改频率前的计划不能套用新规则。
                    if (item.updatedAt().isAfter(cursor)) {
                        cursor = item.updatedAt();
                    }
                    fill(rule, cursor, now, true);
                }
            }
            db.sql(
                            "SELECT payload,cursor_at FROM report_plan WHERE diagnostic_tenant=?"
                                    + " AND enabled=TRUE")
                    .param(tenant)
                    .query(r -> {
                        var s = json.readValue(r.getString(1), ReportSchedule.class);
                        if (tenant.equals(s.owner().tenant()) && s.unapproved().isEmpty()) {
                            fill(
                                    new Recurrence(s.id(), "REPORT", s.cron(), s.zone()),
                                    r.getTimestamp(2).toInstant(),
                                    now,
                                    true);
                        }
                    });
        }

        private void bound() {
            if (batches.size() > MAX_BATCHES) {
                throw new BiException(ErrorCode.RESULT_TOO_LARGE, "任务量过大，请缩短观察窗口");
            }
        }

        private void fill(Recurrence rule, Instant after, Instant until, boolean pending) {
            if (until.isBefore(from) || !after.isBefore(until)) {
                return;
            }
            var cron = CronExpression.parse(rule.cron());
            Instant base = after.isBefore(from) ? from.minusNanos(1) : after;
            var due = cron.next(base.atZone(ZoneId.of(rule.zone())));
            while (due != null && !due.toInstant().isAfter(until)) {
                var next = cron.next(due);
                var key = new Trigger(rule.task(), due.toInstant(), false);
                boolean current = pending && (next == null || next.toInstant().isAfter(until));
                String phase = "MISSED";
                if (current) {
                    phase = "UNSTARTED";
                    Instant hold = holds.get(key);
                    if (hold != null) {
                        phase =
                                hold.isBefore(now.minus(Duration.ofMinutes(3)))
                                        ? "UNKNOWN"
                                        : "WAITING";
                    }
                }
                batches.putIfAbsent(key, new Batch(rule.kind(), phase, 0, 0, key.at()));
                bound();
                due = next;
            }
        }

        /** 按人生成会跨越多个调度周期，仅使用数据库中每个收件范围的最终状态。 */
        private void members() {
            db.sql(
                            """
                            SELECT r.plan_id,r.fired_at,r.state,COUNT(*) AS amount
                            FROM report_recipient_run r JOIN report_plan p ON p.id=r.plan_id
                            WHERE p.diagnostic_tenant=? AND r.fired_at>=? AND r.fired_at<=?
                            GROUP BY r.plan_id,r.fired_at,r.state
                            """)
                    .params(tenant, Timestamp.from(from), Timestamp.from(now))
                    .query(r -> {
                        var batch = match(r.getString(1), r.getTimestamp(2).toInstant(), null);
                        if (batch != null && "MEMBERS".equals(batch.phase)) {
                            batch.settle(r.getString(3), r.getInt(4));
                        }
                    });
            for (Batch batch : batches.values()) {
                if ("MEMBERS".equals(batch.phase)) {
                    batch.phase = batch.settled();
                }
            }
        }

        private @Nullable Batch match(String task, Instant at, @Nullable Boolean manual) {
            if (manual != null) {
                return batches.get(new Trigger(task, at, manual));
            }
            Batch scheduled = batches.get(new Trigger(task, at, false));
            Batch clicked = batches.get(new Trigger(task, at, true));
            return scheduled == null ? clicked : clicked == null ? scheduled : null;
        }

        private void queue() {
            db.sql(
                            """
                            SELECT o.schedule_id,o.channel,o.created_at,o.sent_at,o.state,o.attempts+o.prior_attempts,
                                COALESCE(o.diagnostic_due,d.fired_at),o.diagnostic_manual
                            FROM (
                                SELECT id FROM report_outbox WHERE created_at>=? AND created_at<=?
                                UNION ALL
                                SELECT id FROM report_outbox WHERE sent_at IS NULL AND state IN ('PENDING','RETRY','SENDING') AND created_at<?
                            ) scoped
                            JOIN report_outbox o ON o.id=scoped.id
                            LEFT JOIN report_document d ON d.plan_id=o.schedule_id AND d.id=o.report_id
                            LEFT JOIN report_plan p ON p.id=o.schedule_id AND p.diagnostic_tenant=?
                            LEFT JOIN monitor_item i ON i.id=o.schedule_id AND i.tenant=?
                            WHERE (p.id IS NOT NULL OR i.id IS NOT NULL)
                              AND (o.route_tenant IS NULL OR o.route_tenant=?)
                            """)
                    .params(
                            Timestamp.from(from),
                            Timestamp.from(now),
                            Timestamp.from(from),
                            tenant,
                            tenant,
                            tenant)
                    .query(r -> {
                        var relay =
                                relays.computeIfAbsent(
                                        Channel.valueOf(r.getString(2)), ignored -> new Relay());
                        Instant at = r.getTimestamp(3).toInstant();
                        Timestamp sent = r.getTimestamp(4);
                        String state = r.getString(5);
                        int attempts = r.getInt(6);
                        if (sent == null && !"FAILED".equals(state)) {
                            relay.backlog++;
                            long age = Duration.between(at, now).toSeconds();
                            relay.oldest = relay.oldest == null ? age : Math.max(age, relay.oldest);
                        }
                        if (at.isBefore(from)) {
                            return;
                        }
                        relay.add(sent != null, state, attempts);
                        Timestamp due = r.getTimestamp(7);
                        if (due == null) {
                            return;
                        }
                        Batch batch =
                                match(
                                        r.getString(1),
                                        due.toInstant(),
                                        r.getObject(8, Boolean.class));
                        if (batch == null) {
                            return;
                        }
                        batch.attempts += attempts;
                        if (sent != null) {
                            batch.accepted++;
                            if (sent.toInstant().isAfter(batch.last)) {
                                batch.last = sent.toInstant();
                            }
                        } else if ("FAILED".equals(state)) {
                            batch.failed++;
                        } else {
                            batch.pending++;
                        }
                    });
            long inbox = batches.values().stream().mapToLong(b -> b.inbox).sum();
            if (inbox > 0) {
                var local = new Relay();
                local.items = inbox;
                local.attempts = inbox;
                local.accepted = inbox;
                relays.put(Channel.INBOX, local);
            }
        }

        private DeliverySummary summarize() {
            List<DeliveryBatch> records = new ArrayList<>();
            for (var entry : batches.entrySet()) {
                Trigger key = entry.getKey();
                Batch batch = entry.getValue();
                String state = batch.result(key.at().plus(Duration.ofMinutes(minutes)), now);
                String id = key.task();
                records.add(
                        new DeliveryBatch(
                                batch.kind,
                                id.substring(Math.max(0, id.length() - 8)),
                                key.at(),
                                key.manual(),
                                batch.phase,
                                state,
                                batch.requested,
                                batch.accepted,
                                batch.failed,
                                batch.attempts));
            }
            List<DeliveryKind> tasks =
                    List.of("REPORT", "SUBSCRIPTION", "ALERT").stream()
                            .map(kind ->
                                    summarizeKind(
                                            kind, records, now.minus(Duration.ofMinutes(minutes))))
                            .toList();
            List<DeliveryChannelRow> channels =
                    relays.entrySet().stream().map(e -> e.getValue().row(e.getKey())).toList();
            return new DeliverySummary(
                    from,
                    now,
                    minutes,
                    tasks.stream().mapToInt(DeliveryKind::due).sum(),
                    tasks.stream().mapToInt(DeliveryKind::eligible).sum(),
                    tasks.stream().mapToInt(DeliveryKind::onTime).sum(),
                    tasks.stream().mapToInt(DeliveryKind::manual).sum(),
                    tasks.stream().mapToInt(DeliveryKind::waiting).sum(),
                    tasks.stream().mapToInt(DeliveryKind::missed).sum(),
                    tasks.stream().mapToInt(DeliveryKind::unstarted).sum(),
                    tasks.stream().mapToInt(DeliveryKind::unknown).sum(),
                    channels.stream().mapToLong(DeliveryChannelRow::backlog).sum(),
                    channels.stream()
                            .map(DeliveryChannelRow::oldestSeconds)
                            .filter(java.util.Objects::nonNull)
                            .max(Long::compareTo)
                            .orElse(null),
                    tasks,
                    channels,
                    records.stream()
                            .sorted(Comparator.comparing(DeliveryBatch::firedAt).reversed())
                            .limit(30)
                            .toList());
        }
    }

    private static DeliveryKind summarizeKind(
            String kind, List<DeliveryBatch> records, Instant deadline) {
        var counts = new HashMap<String, Integer>();
        int manual = 0;
        int due = 0;
        int eligible = 0;
        int onTime = 0;
        int late = 0;
        for (var record : records) {
            if (!kind.equals(record.kind())) {
                continue;
            }
            if (record.manual()) {
                manual++;
                continue;
            }
            due++;
            counts.merge(record.phase(), 1, Integer::sum);
            if (record.firedAt().isAfter(deadline) || "QUIET".equals(record.delivery())) {
                continue;
            }
            eligible++;
            if ("ON_TIME".equals(record.delivery())) {
                onTime++;
            }
            if ("LATE".equals(record.delivery())) {
                late++;
            }
        }
        return new DeliveryKind(
                kind,
                due,
                manual,
                counts.getOrDefault("WAITING", 0),
                counts.getOrDefault("MISSED", 0),
                counts.getOrDefault("UNSTARTED", 0),
                counts.getOrDefault("RUNNING", 0),
                counts.getOrDefault("SKIPPED", 0),
                counts.getOrDefault("QUIET", 0),
                counts.getOrDefault("WITHHELD", 0),
                counts.getOrDefault("FAILED", 0),
                counts.getOrDefault("PARTIAL", 0),
                eligible,
                onTime,
                late,
                counts.getOrDefault("UNKNOWN", 0));
    }
}
