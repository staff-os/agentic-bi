package io.staffos.app.diagnostics;

import io.staffos.app.intelligence.LineageService;
import io.staffos.app.intelligence.LineageService.LineageEntry;
import io.staffos.app.intelligence.ReconciliationTasks;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.datasource.SyncSummary;
import io.staffos.freshness.FreshnessService;
import io.staffos.quality.QualityAssessment;
import io.staffos.query.result.QualityLookup;
import io.staffos.query.result.QueryQuality;
import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 运行诊断只读元数据，目录、检查和冻结批次均按当前授权重新核验。 */
@Service
public class DataHealth {
    private final JdbcClient db;
    private final JsonMapper json;
    private final LineageService lineage;
    private final SemanticRepository semantics;
    private final FreshnessService freshness;
    private final QualityAssessment quality;
    private final ReconciliationTasks checks;
    private final Clock clock;
    private final ZoneId zone;

    public DataHealth(
            JdbcClient db,
            JsonMapper json,
            LineageService lineage,
            SemanticRepository semantics,
            FreshnessService freshness,
            QualityAssessment quality,
            ReconciliationTasks checks,
            Clock clock,
            ZoneId zone) {
        this.db = db;
        this.json = json;
        this.lineage = lineage;
        this.semantics = semantics;
        this.freshness = freshness;
        this.quality = quality;
        this.checks = checks;
        this.clock = clock;
        this.zone = zone;
    }

    public record DataHealthReport(
            Instant since,
            Instant until,
            LocalDate businessDay,
            List<DataHealthRow> datasets,
            List<CaliberTransition> transitions,
            List<BalanceCheck> balances,
            List<BoardHealth> boards) {}

    public record DataHealthRow(
            String key,
            String name,
            String freshness,
            @Nullable String latest,
            @Nullable String expected,
            @Nullable Instant verifiedAt,
            @Nullable Instant syncedAt,
            @Nullable String syncState,
            @Nullable Instant refreshedAt,
            long policyVersion,
            @Nullable Instant policyAt,
            long ruleVersion,
            @Nullable Instant checkedAt,
            LocalDate fromDay,
            LocalDate throughDay,
            String outcome,
            String coverage,
            @Nullable Long checkedDays,
            @Nullable Long requestedDays,
            boolean held,
            boolean incomplete) {}

    public record CaliberTransition(
            String key,
            String name,
            @Nullable Integer previous,
            int next,
            int current,
            boolean rollback,
            Instant changedAt) {}

    public record BalanceCheck(
            Instant createdAt,
            long version,
            String state,
            @Nullable Integer different,
            @Nullable Integer missing,
            @Nullable Integer uncertain) {}

    public record BoardHealth(
            String key,
            String name,
            int version,
            String kind,
            long batches,
            long requests,
            long partial,
            long unsuccessful,
            long errors,
            long cancelled,
            long timeouts,
            long denied,
            @Nullable Long firstMs,
            long lastMs,
            long slowestMs,
            Instant latest) {}

    private record RuleStatus(
            String key, long ruleVersion, @Nullable Instant checkedAt, boolean incomplete) {}

    private record SyncStatus(String key, @Nullable Instant sync, @Nullable String syncState) {}

    private record PolicyStatus(String key, long policyVersion, @Nullable Instant policyAt) {}

    public DataHealthReport report(Scope scope, int hours) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "只有管理员可查看数据健康");
        }
        if (hours != 24 && hours != 72 && hours != 168) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择近 24、72 或 168 小时");
        }
        Instant until = Instant.now();
        Instant since = until.minus(hours, ChronoUnit.HOURS);
        var catalog = lineage.catalog(scope);
        var model = semantics.current(scope);
        var day = clock.instant().atZone(zone).toLocalDate();
        var records =
                checks.mine(scope).stream()
                        .filter(r ->
                                !r.createdAt().isBefore(since) && r.createdAt().isBefore(until))
                        .map(r -> {
                            var counts = r.counts();
                            return new BalanceCheck(
                                    r.createdAt(),
                                    r.rev(),
                                    r.state().name(),
                                    counts == null ? null : counts.different(),
                                    counts == null
                                            ? null
                                            : counts.missingActual() + counts.missingControl(),
                                    counts == null ? null : counts.unknown());
                        })
                        .toList();
        return new DataHealthReport(
                since,
                until,
                day,
                datasets(scope, model, labels(catalog, "dataset"), day, hours / 24),
                changes(scope, model, labels(catalog, "metric"), since, until),
                records,
                boards(scope, labels(catalog, "dashboard"), since, until));
    }

    private static Map<String, String> labels(List<LineageEntry> catalog, String kind) {
        return catalog.stream()
                .filter(e -> e.kind().equals(kind))
                .collect(
                        Collectors.toMap(
                                LineageEntry::key, LineageEntry::name, (left, right) -> left));
    }

    private static @Nullable Instant instant(@Nullable Timestamp at) {
        return at == null ? null : at.toInstant();
    }

    private Map<String, RuleStatus> status(String tenant) {
        return db
                .sql(
                        """
                        SELECT q.dataset,q.rule_rev,q.next_seq,q.applied_seq,r.checked_at
                        FROM dataset_quality q LEFT JOIN quality_run r ON r.tenant=q.tenant AND r.dataset=q.dataset
                          AND r.seq=q.applied_seq AND r.rule_rev=q.rule_rev AND r.applied=TRUE
                        WHERE q.tenant=? AND q.enabled=TRUE
                        """)
                .param(tenant)
                .query((r, i) ->
                        new RuleStatus(
                                r.getString("dataset"),
                                r.getLong("rule_rev"),
                                instant(r.getTimestamp("checked_at")),
                                r.getLong("next_seq") > r.getLong("applied_seq")))
                .list()
                .stream()
                .collect(Collectors.toMap(RuleStatus::key, s -> s));
    }

    private Map<String, SyncStatus> syncs(String tenant) {
        return db
                .sql(
                        """
                        SELECT d.ds_key,d.last_sync,s.state FROM data_source d LEFT JOIN data_source_sync s ON s.ds_key=d.ds_key
                        WHERE d.tenant=?
                        """)
                .param(tenant)
                .query((r, i) -> {
                    String summary = r.getString("last_sync");
                    Instant synced =
                            summary == null
                                    ? null
                                    : json.readValue(summary, SyncSummary.class).at();
                    return new SyncStatus(r.getString("ds_key"), synced, r.getString("state"));
                })
                .list()
                .stream()
                .collect(Collectors.toMap(SyncStatus::key, s -> s));
    }

    private Map<String, PolicyStatus> policies(String tenant) {
        return db
                .sql("SELECT dataset,version,updated_at FROM perm_dataset_policy WHERE tenant=?")
                .param(tenant)
                .query((r, i) ->
                        new PolicyStatus(
                                r.getString("dataset"),
                                r.getLong("version"),
                                instant(r.getTimestamp("updated_at"))))
                .list()
                .stream()
                .collect(Collectors.toMap(PolicyStatus::key, s -> s));
    }

    private List<DataHealthRow> datasets(
            Scope scope,
            SemanticModel model,
            Map<String, String> names,
            LocalDate today,
            int days) {
        var rules = status(scope.tenant());
        var sources = syncs(scope.tenant());
        var policies = policies(scope.tenant());
        var rows = new ArrayList<DataHealthRow>();
        for (var entry : freshness.list(scope.tenant())) {
            var key = entry.dataset();
            var ds = model.dataset(key).orElse(null);
            if (ds == null || !names.containsKey(key)) {
                continue;
            }
            var rule = rules.get(key);
            var sync = sources.get(ds.dataSource());
            var policy = policies.get(key);
            // 时效有声明时以应到日期为准，避免数据迟到时把旧日期的通过当作本轮覆盖。
            var expected = entry.expected();
            var latest = entry.latest();
            var end = expected != null ? expected : latest != null ? latest : today;
            var from = end.minusDays(days - 1L);
            var target =
                    new QualityLookup.Target(
                            key,
                            ds.dataSource(),
                            QualityLookup.binding(ds),
                            true,
                            zone.getId(),
                            List.of(new Period(from, end)));
            QueryQuality result =
                    quality.assess(scope, List.of(target), freshness.version(ds.dataSource()));
            boolean pending = rule != null && rule.incomplete();
            QueryQuality checked = pending ? null : result;
            rows.add(
                    new DataHealthRow(
                            key,
                            names.get(key),
                            entry.status().name(),
                            asText(entry.latestAt(), latest),
                            asText(entry.expectedAt(), expected),
                            entry.checkedAt(),
                            sync == null ? null : sync.sync(),
                            sync == null ? null : sync.syncState(),
                            entry.notifiedAt(),
                            policy == null ? 0 : policy.policyVersion(),
                            policy == null ? null : policy.policyAt(),
                            rule == null ? 0 : rule.ruleVersion(),
                            rule == null ? null : rule.checkedAt(),
                            from,
                            end,
                            checked == null ? "UNKNOWN" : checked.outcome().name(),
                            checked == null ? "UNKNOWN" : checked.coverage().name(),
                            checked == null ? null : checked.checkedDays(),
                            checked == null ? null : checked.requestedDays(),
                            result != null && result.held(),
                            pending));
        }
        rows.sort(
                Comparator.comparing((DataHealthRow r) -> !"LATE".equals(r.freshness()))
                        .thenComparing(r -> !"FAIL".equals(r.outcome()))
                        .thenComparing(DataHealthRow::name));
        return List.copyOf(rows);
    }

    private static @Nullable String asText(
            java.time.@Nullable LocalDateTime time, @Nullable LocalDate day) {
        return time != null ? time.toString() : day != null ? day.toString() : null;
    }

    private List<CaliberTransition> changes(
            Scope scope,
            SemanticModel model,
            Map<String, String> names,
            Instant since,
            Instant until) {
        return db
                .sql(
                        """
                        SELECT metric_key,from_version,to_version,rolled_back,switched_at
                        FROM diagnostic_caliber WHERE tenant=? AND switched_at>=? AND switched_at<? ORDER BY switched_at DESC
                        """)
                .params(scope.tenant(), Timestamp.from(since), Timestamp.from(until))
                .query((r, i) -> {
                    String key = r.getString(1);
                    var current =
                            model.metric(key).map(x -> x.defaultCaliber()).flatMap(model::caliber);
                    return new CaliberTransition(
                            key,
                            names.getOrDefault(key, ""),
                            r.getObject(2, Integer.class),
                            r.getInt(3),
                            current.map(c -> c.version()).orElse(0),
                            r.getBoolean(4),
                            r.getTimestamp(5).toInstant());
                })
                .list()
                .stream()
                .filter(r -> names.containsKey(r.key()) && r.current() > 0)
                .toList();
    }

    private List<BoardHealth> boards(
            Scope scope, Map<String, String> names, Instant since, Instant until) {
        return db
                .sql(
                        """
                        SELECT dashboard_id,revision,kind,COUNT(*),SUM(requests),
                          SUM(CASE WHEN successes>0 AND successes<requests OR mixed>0 THEN 1 ELSE 0 END),
                          SUM(CASE WHEN successes=0 AND mixed=0 THEN 1 ELSE 0 END),
                          SUM(requests-successes),SUM(cancelled),SUM(timeouts),SUM(denied),
                          MAX(first_at-first_start),MAX(last_at-first_start),MAX(slowest),MAX(last_at)
                        FROM (
                          SELECT dashboard_id,revision,kind,batch_key,COUNT(*) AS requests,
                            SUM(CASE WHEN outcome='OK' THEN 1 ELSE 0 END) AS successes,
                            SUM(CASE WHEN outcome='PARTIAL' THEN 1 ELSE 0 END) AS mixed,
                            SUM(CASE WHEN outcome='CANCELLED' THEN 1 ELSE 0 END) AS cancelled,
                            SUM(CASE WHEN outcome='TIMEOUT' THEN 1 ELSE 0 END) AS timeouts,
                            SUM(CASE WHEN outcome='DENIED' THEN 1 ELSE 0 END) AS denied,
                            MIN(started_at) AS first_start,
                            MIN(CASE WHEN outcome='OK' THEN ended_at END) AS first_at,
                            MAX(ended_at) AS last_at,MAX(elapsed_ms) AS slowest
                          FROM diagnostic_widget
                          WHERE tenant=? AND started_at>=? AND started_at<?
                          GROUP BY dashboard_id,revision,kind,batch_key
                        ) batches
                        GROUP BY dashboard_id,revision,kind ORDER BY MAX(last_at) DESC
                        """)
                .params(scope.tenant(), since.toEpochMilli(), until.toEpochMilli())
                .query((r, i) -> {
                    String id = r.getString(1);
                    return new BoardHealth(
                            id,
                            names.getOrDefault(id, ""),
                            r.getInt(2),
                            r.getString(3),
                            r.getLong(4),
                            r.getLong(5),
                            r.getLong(6),
                            r.getLong(7),
                            r.getLong(8),
                            r.getLong(9),
                            r.getLong(10),
                            r.getLong(11),
                            r.getObject(12, Long.class),
                            r.getLong(13),
                            r.getLong(14),
                            Instant.ofEpochMilli(r.getLong(15)));
                })
                .list()
                .stream()
                .filter(r -> names.containsKey(r.key()))
                .toList();
    }
}
