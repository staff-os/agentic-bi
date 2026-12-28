package io.staffos.app.diagnostics;

import io.staffos.app.intelligence.LineageService;
import io.staffos.app.intelligence.LineageService.LineageEntry;
import io.staffos.app.intelligence.ReconciliationTasks;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.dashboard.DashboardSpec;
import io.staffos.datasource.SyncSummary;
import io.staffos.freshness.FreshnessService;
import io.staffos.quality.QualityAssessment;
import io.staffos.query.result.QualityLookup;
import io.staffos.query.result.QueryQuality;
import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
        var model = semantics.current(scope);
        var datasetNames = new HashMap<String, String>();
        for (var ds : model.datasets()) {
            if (SemanticSearch.visible(model, ds.domain(), scope)) {
                datasetNames.put(ds.key(), ds.name());
            }
        }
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
                datasets(scope, model, datasetNames, day, hours / 24),
                changes(scope, model, since, until),
                records,
                boards(scope, since, until));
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
        record Candidate(
                FreshnessService.DatasetFreshness entry,
                Dataset ds,
                LocalDate from,
                LocalDate end,
                QualityLookup.Target target) {}
        var candidates = new ArrayList<Candidate>();
        var targetsBySource = new LinkedHashMap<String, List<QualityLookup.Target>>();
        for (var entry : freshness.list(scope.tenant())) {
            var key = entry.dataset();
            var ds = model.dataset(key).orElse(null);
            if (ds == null || !names.containsKey(key)) {
                continue;
            }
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
            candidates.add(new Candidate(entry, ds, from, end, target));
            targetsBySource.computeIfAbsent(ds.dataSource(), k -> new ArrayList<>()).add(target);
        }
        var qualityByDataset = new HashMap<String, QueryQuality>();
        for (var group : targetsBySource.entrySet()) {
            String version = freshness.version(group.getKey());
            qualityByDataset.putAll(quality.assessEach(scope, group.getValue(), version));
        }
        var rows = new ArrayList<DataHealthRow>(candidates.size());
        for (var c : candidates) {
            var key = c.entry().dataset();
            rows.add(
                    toHealthRow(
                            c.entry(),
                            names.get(key),
                            c.from(),
                            c.end(),
                            rules.get(key),
                            sources.get(c.ds().dataSource()),
                            policies.get(key),
                            qualityByDataset.get(key)));
        }
        rows.sort(
                Comparator.comparing((DataHealthRow r) -> !"LATE".equals(r.freshness()))
                        .thenComparing(r -> !"FAIL".equals(r.outcome()))
                        .thenComparing(DataHealthRow::name));
        return List.copyOf(rows);
    }

    private static DataHealthRow toHealthRow(
            FreshnessService.DatasetFreshness entry,
            String name,
            LocalDate from,
            LocalDate end,
            @Nullable RuleStatus rule,
            @Nullable SyncStatus sync,
            @Nullable PolicyStatus policy,
            @Nullable QueryQuality result) {
        boolean pending = rule != null && rule.incomplete();
        QueryQuality checked = pending ? null : result;
        return new DataHealthRow(
                entry.dataset(),
                name,
                entry.status().name(),
                asText(entry.latestAt(), entry.latest()),
                asText(entry.expectedAt(), entry.expected()),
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
                pending);
    }

    private static @Nullable String asText(
            java.time.@Nullable LocalDateTime time, @Nullable LocalDate day) {
        return time != null ? time.toString() : day != null ? day.toString() : null;
    }

    private List<CaliberTransition> changes(
            Scope scope, SemanticModel model, Instant since, Instant until) {
        record RawTransition(
                String key,
                @Nullable Integer previous,
                int next,
                boolean rollback,
                Instant changedAt) {}
        var raw =
                db.sql(
                                """
                                SELECT metric_key,from_version,to_version,rolled_back,switched_at
                                FROM diagnostic_caliber WHERE tenant=? AND switched_at>=? AND switched_at<? ORDER BY switched_at DESC
                                """)
                        .params(scope.tenant(), Timestamp.from(since), Timestamp.from(until))
                        .query((r, i) ->
                                new RawTransition(
                                        r.getString(1),
                                        r.getObject(2, Integer.class),
                                        r.getInt(3),
                                        r.getBoolean(4),
                                        r.getTimestamp(5).toInstant()))
                        .list();
        if (raw.isEmpty()) {
            return List.of();
        }
        var names = labels(lineage.catalog(scope), "metric");
        var out = new ArrayList<CaliberTransition>(raw.size());
        for (var r : raw) {
            if (!names.containsKey(r.key())) {
                continue;
            }
            int current =
                    model.metric(r.key())
                            .map(x -> x.defaultCaliber())
                            .flatMap(model::caliber)
                            .map(c -> c.version())
                            .orElse(0);
            if (current > 0) {
                out.add(
                        new CaliberTransition(
                                r.key(),
                                names.get(r.key()),
                                r.previous(),
                                r.next(),
                                current,
                                r.rollback(),
                                r.changedAt()));
            }
        }
        return out;
    }

    private String boardTitle(@Nullable String published, String fallback) {
        if (published != null && !published.isBlank()) {
            try {
                String parsed = json.readValue(published, DashboardSpec.class).title();
                if (parsed != null && !parsed.isBlank()) {
                    return parsed;
                }
            } catch (RuntimeException ignored) {
                /* 损坏的发布快照退回看板标题字段。 */
            }
        }
        return fallback;
    }

    private List<BoardHealth> boards(Scope scope, Instant since, Instant until) {
        return db.sql(
                        """
                        SELECT b.dashboard_id,d.title,d.published,b.revision,b.kind,b.batch_count,b.total_requests,
                          b.partial_count,b.unsuccessful_count,b.error_count,b.cancelled_count,b.timeout_count,
                          b.denied_count,b.first_ms,b.last_ms,b.slowest_ms,b.latest_at
                        FROM (
                          SELECT dashboard_id,revision,kind,COUNT(*) AS batch_count,SUM(requests) AS total_requests,
                            SUM(CASE WHEN successes>0 AND successes<requests OR mixed>0 THEN 1 ELSE 0 END) AS partial_count,
                            SUM(CASE WHEN successes=0 AND mixed=0 THEN 1 ELSE 0 END) AS unsuccessful_count,
                            SUM(requests-successes) AS error_count,SUM(cancelled) AS cancelled_count,
                            SUM(timeouts) AS timeout_count,SUM(denied) AS denied_count,
                            MAX(first_at-first_start) AS first_ms,MAX(last_at-first_start) AS last_ms,
                            MAX(slowest) AS slowest_ms,MAX(last_at) AS latest_at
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
                          GROUP BY dashboard_id,revision,kind
                        ) b
                        JOIN dashboard d ON d.id=b.dashboard_id AND d.tenant=? AND d.published IS NOT NULL
                        ORDER BY b.latest_at DESC
                        """)
                .params(scope.tenant(), since.toEpochMilli(), until.toEpochMilli(), scope.tenant())
                .query((r, i) ->
                        new BoardHealth(
                                r.getString(1),
                                boardTitle(r.getString(3), r.getString(2)),
                                r.getInt(4),
                                r.getString(5),
                                r.getLong(6),
                                r.getLong(7),
                                r.getLong(8),
                                r.getLong(9),
                                r.getLong(10),
                                r.getLong(11),
                                r.getLong(12),
                                r.getLong(13),
                                r.getObject(14, Long.class),
                                r.getLong(15),
                                r.getLong(16),
                                Instant.ofEpochMilli(r.getLong(17))))
                .list();
    }
}
