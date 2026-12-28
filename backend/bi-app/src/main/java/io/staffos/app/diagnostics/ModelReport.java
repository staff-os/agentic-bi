package io.staffos.app.diagnostics;

import io.staffos.app.config.ModelCatalog;
import io.staffos.app.diagnostics.ModelMeter.Origin;
import io.staffos.app.diagnostics.ModelMeter.Target;
import io.staffos.app.intelligence.EmbeddingSettings;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 只在本租户内对照模型配置版本。估价按调用开始时间匹配，不将最新价格套用到历史调用。 */
@Service
public class ModelReport {
    private final JdbcClient db;
    private final ModelCatalog catalog;
    private final EmbeddingSettings vectors;
    private final ModelMeter meter;
    private final JsonMapper json;

    public ModelReport(
            javax.sql.DataSource db,
            ModelCatalog catalog,
            EmbeddingSettings vectors,
            ModelMeter meter,
            JsonMapper json) {
        var reader = new org.springframework.jdbc.core.JdbcTemplate(db);
        reader.setFetchSize(1000);
        this.db = JdbcClient.create(reader);
        this.catalog = catalog;
        this.vectors = vectors;
        this.meter = meter;
        this.json = json;
    }

    public record ModelPrice(
            long revision, Instant startsAt, BigDecimal inputRate, BigDecimal outputRate) {}

    public record AttemptStats(
            long calls,
            long failures,
            long timeouts,
            long limited,
            long invalid,
            long rejected,
            long retries,
            long fallbacks,
            long backups,
            long reported,
            long tokens,
            long priced,
            @Nullable BigDecimal cost,
            long operations,
            long delivered,
            @Nullable BigDecimal perDelivery,
            @Nullable Long averageMs,
            Map<String, Long> purposes) {}

    public record ModelVersionRow(
            String versionKey,
            String name,
            Origin origin,
            boolean current,
            @Nullable ModelPrice price,
            AttemptStats stats) {}

    public record ModelOperationsReport(
            int hours,
            Instant from,
            Instant until,
            AttemptStats summary,
            List<ModelVersionRow> versions) {}

    private record Attempt(
            String key,
            Origin origin,
            String purpose,
            String outcome,
            boolean retried,
            boolean fallback,
            boolean backup,
            long millis,
            long input,
            long output,
            long total,
            @Nullable String operation,
            boolean delivered,
            Instant at) {}

    private record NamedTarget(String name, Origin origin) {}

    private static void authorize(Scope scope) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅管理员可查看模型运行状态");
        }
    }

    private Map<String, NamedTarget> active(Scope scope) {
        var targets = new LinkedHashMap<String, NamedTarget>();
        catalog.diagnosticTargets(scope)
                .forEach((key, value) ->
                        targets.put(key, new NamedTarget(value.name(), value.origin())));
        var vector = vectors.diagnosticTarget(scope);
        if (vector != null) {
            targets.put(
                    vector.key(),
                    new NamedTarget(
                            vector.origin() == Origin.VECTOR ? "租户向量模型" : "部署向量模型",
                            vector.origin()));
        }
        return targets;
    }

    public ModelPrice update(
            Scope scope, String key, long revision, BigDecimal input, BigDecimal output) {
        authorize(scope);
        var target = active(scope).get(key);
        if (target == null) {
            throw new BiException(ErrorCode.NOT_FOUND, "模型版本已变更，请刷新");
        }
        if ((target.origin() == Origin.VECTOR || target.origin() == Origin.VECTOR_DEFAULT)
                && output.signum() != 0) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "向量模型只填写输入单价");
        }
        long current =
                db.sql(
                                "SELECT COALESCE(MAX(revision),0) FROM model_tariff WHERE tenant=?"
                                        + " AND version_key=?")
                        .params(scope.tenant(), key)
                        .query(Long.class)
                        .single();
        if (revision != current) {
            throw conflict();
        }
        Instant now = Instant.now();
        try {
            db.sql(
                            "INSERT INTO"
                                + " model_tariff(tenant,version_key,revision,starts_at,input_rate,output_rate)"
                                + " VALUES (?,?,?,?,?,?)")
                    .params(scope.tenant(), key, revision + 1, Timestamp.from(now), input, output)
                    .update();
        } catch (DuplicateKeyException ex) {
            throw conflict();
        }
        return new ModelPrice(revision + 1, now, input, output);
    }

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "单价已修改，请刷新后重试");
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public ModelOperationsReport overview(Scope scope, int hours) {
        authorize(scope);
        if (!Set.of(24, 72, 168).contains(hours)) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择 24、72 或 168 小时");
        }
        Instant until = Instant.now();
        Instant from = until.minus(Duration.ofHours(Math.min(hours, 24 * meter.retention())));
        var active = active(scope);
        var all = new LinkedHashMap<>(active);
        var known = new HashMap<String, String>();
        active.forEach((key, target) -> known.put(Target.family(key), target.name() + " · 历史配置"));
        var prices = prices(scope.tenant());
        var stats = new HashMap<String, Counters>();
        var summary = new Counters();
        try (var rows =
                db
                        .sql(
                                """
                                SELECT a.*,e.delivery_level,e.operation_terminal FROM model_attempt a
                                LEFT JOIN session_event e ON e.session_id=a.session_id AND e.operation_id=a.operation_id
                                  AND e.type='turn_done' AND e.operation_terminal IS NOT NULL
                                  AND e.seq=(SELECT MIN(t.seq) FROM session_event t
                                    WHERE t.session_id=a.session_id AND t.operation_id=a.operation_id
                                    AND t.type='turn_done' AND t.operation_terminal IS NOT NULL)
                                WHERE a.tenant=? AND a.called_at>=? AND a.called_at<? ORDER BY a.called_at DESC
                                """)
                        .params(scope.tenant(), Timestamp.from(from), Timestamp.from(until))
                        .query((r, i) ->
                                new Attempt(
                                        r.getString("version_key"),
                                        Origin.valueOf(r.getString("origin")),
                                        r.getString("purpose"),
                                        r.getString("outcome"),
                                        r.getBoolean("retried"),
                                        r.getBoolean("fallback"),
                                        r.getBoolean("backup"),
                                        r.getLong("elapsed_ms"),
                                        r.getLong("input_tokens"),
                                        r.getLong("output_tokens"),
                                        r.getLong("total_tokens"),
                                        r.getString("operation_id"),
                                        r.getInt("delivery_level") == 4
                                                && delivered(r.getString("operation_terminal")),
                                        r.getTimestamp("called_at").toInstant()))
                        .stream()) {
            rows.forEach(row -> {
                var key = row.key();
                all.computeIfAbsent(
                        key,
                        k ->
                                new NamedTarget(
                                        known.getOrDefault(
                                                Target.family(k), inactive(row.origin())),
                                        row.origin()));
                var history = prices.get(key);
                var price = history == null ? null : history.floorEntry(row.at());
                var rate = price == null ? null : price.getValue();
                stats.computeIfAbsent(key, k -> new Counters()).include(row, rate);
                if (!"TEST".equals(row.purpose())) {
                    summary.include(row, rate);
                }
            });
        }
        var versions =
                all.entrySet().stream()
                        .map(e -> {
                            var key = e.getKey();
                            var history = prices.get(key);
                            var price = history == null ? null : history.lastEntry().getValue();
                            return new ModelVersionRow(
                                    key,
                                    e.getValue().name(),
                                    e.getValue().origin(),
                                    active.containsKey(key),
                                    price,
                                    stats.getOrDefault(key, new Counters()).view());
                        })
                        .toList();
        return new ModelOperationsReport(hours, from, until, summary.view(), versions);
    }

    private boolean delivered(String terminal) {
        var data = json.readTree(terminal);
        return "COMPLETED".equals(data.path("status").asString(""))
                && Set.of("DATA", "REPORT").contains(data.path("outcome").asString(""));
    }

    private static String inactive(Origin origin) {
        return switch (origin) {
            case CHAT_TEST -> "对话连接测试";
            case VECTOR_TEST -> "向量连接测试";
            case TENANT -> "租户模型 · 历史配置";
            case DEPLOYMENT -> "部署模型 · 历史配置";
            case VECTOR, VECTOR_DEFAULT -> "向量模型 · 历史配置";
        };
    }

    private Map<String, NavigableMap<Instant, ModelPrice>> prices(String tenant) {
        var out = new HashMap<String, NavigableMap<Instant, ModelPrice>>();
        db.sql("SELECT * FROM model_tariff WHERE tenant=? ORDER BY revision")
                .param(tenant)
                .query((r, i) -> {
                    Instant at = r.getTimestamp("starts_at").toInstant();
                    out.computeIfAbsent(r.getString("version_key"), k -> new TreeMap<>())
                            .put(
                                    at,
                                    new ModelPrice(
                                            r.getLong("revision"),
                                            at,
                                            r.getBigDecimal("input_rate"),
                                            r.getBigDecimal("output_rate")));
                    return 1;
                })
                .list();
        return out;
    }

    private static final class Counters {
        private final Set<String> operations = new HashSet<>();
        private final Set<String> delivered = new HashSet<>();
        private final Map<String, Long> purposes = new TreeMap<>();
        private long calls;
        private long failures;
        private long timeouts;
        private long limited;
        private long invalid;
        private long rejected;
        private long retries;
        private long fallbacks;
        private long backups;
        private long reported;
        private long tokens;
        private long priced;
        private BigDecimal cost = BigDecimal.ZERO;
        private BigDecimal operationCost = BigDecimal.ZERO;
        private long missingOperationCost;
        private long elapsed;

        void include(Attempt a, @Nullable ModelPrice rate) {
            calls++;
            purposes.merge(a.purpose(), 1L, Long::sum);
            if (a.operation() != null) {
                operations.add(a.operation());
                if (a.delivered()) {
                    delivered.add(a.operation());
                }
            }
            elapsed += a.millis();
            switch (a.outcome()) {
                case "TIMEOUT" -> timeouts++;
                case "LIMITED" -> limited++;
                case "INVALID" -> invalid++;
                case "REJECTED" -> rejected++;
                case "ERROR" -> failures++;
                default -> {
                    /* 已完成 */
                }
            }
            if (a.retried()) {
                retries++;
            }
            if (a.fallback()) {
                fallbacks++;
            }
            if (a.backup()) {
                backups++;
            }
            if (a.total() >= 0) {
                reported++;
                tokens += a.total();
            }
            if (rate == null || a.input() < 0 || a.output() < 0) {
                if (a.operation() != null) {
                    missingOperationCost++;
                }
                return;
            }
            priced++;
            BigDecimal charge =
                    rate.inputRate()
                            .multiply(BigDecimal.valueOf(a.input()))
                            .add(rate.outputRate().multiply(BigDecimal.valueOf(a.output())))
                            .movePointLeft(6);
            cost = cost.add(charge);
            if (a.operation() != null) {
                operationCost = operationCost.add(charge);
            }
        }

        AttemptStats view() {
            BigDecimal perDelivery =
                    delivered.isEmpty() || missingOperationCost > 0
                            ? null
                            : operationCost.divide(
                                    BigDecimal.valueOf(delivered.size()), 12, RoundingMode.HALF_UP);
            return new AttemptStats(
                    calls,
                    failures,
                    timeouts,
                    limited,
                    invalid,
                    rejected,
                    retries,
                    fallbacks,
                    backups,
                    reported,
                    tokens,
                    priced,
                    priced > 0 ? cost : null,
                    operations.size(),
                    delivered.size(),
                    perDelivery,
                    calls == 0 ? null : elapsed / calls,
                    Map.copyOf(purposes));
        }
    }
}
