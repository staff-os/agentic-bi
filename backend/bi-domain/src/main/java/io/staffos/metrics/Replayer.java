package io.staffos.metrics;

import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.SemanticQuery.Options;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Runs a metric under two calibers on recent data and lines the numbers up. */
final class Replayer {
    /** Complete weeks compared. */
    static final int WEEKS = 8;

    /** 按维度拆分时最多保留的取值个数。试算随版本保存，不能存下全部取值。 */
    static final int SPLIT_ROWS = 20;

    private static final Comparator<Replay.Compared> LARGEST_DIFFERENCE_FIRST =
            Comparator.comparingDouble(Replayer::difference)
                    .reversed()
                    .thenComparing(Replay.Compared::label);

    /** 新指标没有旧口径可比，按数值排列，负数排在正数之后，没有数据的排在最后。 */
    private static final Comparator<Replay.Compared> HIGHEST_VALUE_FIRST =
            Comparator.comparing(
                            Replay.Compared::after,
                            Comparator.nullsLast(Comparator.<Double>reverseOrder()))
                    .thenComparing(Replay.Compared::label);

    private static final Options NO_CACHE = new Options("none", null, "bypass", null);

    private final QueryService queries;
    private final Clock clock;

    Replayer(QueryService queries, Clock clock) {
        this.queries = queries;
        this.clock = clock;
    }

    /**
     * Compares {@code after} with {@code before} (null for a new metric) on {@code model}.
     *
     * @param dimension split last week by this dimension, or null for none
     */
    Replay compare(
            SemanticModel model,
            String metric,
            @Nullable String before,
            String after,
            @Nullable String dimension,
            Scope scope) {
        boolean wholePeriod =
                isConversion(model, metric, after)
                        || (before != null && isConversion(model, metric, before));
        Map<String, Double> weeksAfter = weekly(model, metric, after, wholePeriod, scope);
        Map<String, Double> weeksBefore =
                before == null ? Map.of() : weekly(model, metric, before, wholePeriod, scope);
        List<Replay.Compared> weeks = rows(weeksBefore, weeksAfter);
        List<Replay.Compared> split = List.of();
        Replay.Coverage coverage = null;
        if (dimension != null) {
            QueryResult r = byDimension(model, metric, before, after, dimension, scope);
            coverage = new Replay.Coverage(r.rows().size(), r.truncated());
            split =
                    pairs(r, metric).stream()
                            .sorted(before == null ? HIGHEST_VALUE_FIRST : LARGEST_DIFFERENCE_FIRST)
                            .limit(SPLIT_ROWS)
                            .toList();
        }
        return new Replay(weeks, dimension, split, coverage, scope.userId(), clock.instant());
    }

    /** 新旧差值，没有数据的一侧按 0 计。 */
    private static double difference(Replay.Compared r) {
        return Math.abs(orZero(r.after()) - orZero(r.before()));
    }

    private static double orZero(@Nullable Double v) {
        return v == null ? 0 : v;
    }

    /** The metric's weekly values under its current caliber. */
    List<Replay.Compared> trend(SemanticModel model, String metric, Scope scope) {
        boolean wholePeriod = isConversion(model, metric, null);
        return rows(Map.of(), weekly(model, metric, null, wholePeriod, scope));
    }

    private Map<String, Double> weekly(
            SemanticModel model,
            String metric,
            @Nullable String caliber,
            boolean wholePeriod,
            Scope scope) {
        TimeSpec time =
                new TimeSpec(
                        null,
                        wholePeriod ? null : "week",
                        TimeRange.relative("last_n_weeks", WEEKS),
                        List.of(),
                        null,
                        null);
        List<MetricRef> metrics = List.of(new MetricRef(metric, caliber, null));
        QueryResult r = queries.execute(query(metrics, List.of(), time), model, scope);
        return values(r);
    }

    private static boolean isConversion(
            SemanticModel model, String metric, @Nullable String caliber) {
        if (caliber != null) {
            return model.caliber(caliber).map(MetricCaliber::isConversion).orElse(false);
        }
        return model.metric(metric)
                .map(Metric::defaultCaliber)
                .flatMap(model::caliber)
                .map(MetricCaliber::isConversion)
                .orElse(false);
    }

    /**
     * 上周按维度拆开的值，新旧口径在一条查询里算出，由数据库按维度原值配对。不能分别查询再按显示的名称配对：
     * 脱敏后不同的取值可能名称相同，分别取数时还可能被行数上限截在不同位置。
     */
    private QueryResult byDimension(
            SemanticModel model,
            String metric,
            @Nullable String before,
            String after,
            String dimension,
            Scope scope) {
        TimeSpec time =
                new TimeSpec(
                        null, null, TimeRange.relative("last_week", null), List.of(), null, null);
        List<DimensionRef> dims = List.of(DimensionRef.of(dimension));
        List<MetricRef> metrics = new ArrayList<>(List.of(new MetricRef(metric, after, null)));
        SemanticModel trial = model;
        if (before != null) {
            // 一条查询里同一指标只能用一个口径，旧口径放在临时指标上。只改内存中的副本，不会发布。
            Metric old = beforeMetric(model, metric, before);
            MetricCaliber caliber = caliberOf(old, model.caliber(before).orElseThrow());
            trial = model.toBuilder().putMetric(old).putCaliber(caliber).build();
            metrics.add(new MetricRef(old.key(), caliber.id(), null));
        }
        // execute 只返回预览行，须取全部行再比较。
        return queries.allRows(query(metrics, dims, time), trial, scope);
    }

    /** 承载旧口径的临时指标，除标识和口径外与原指标相同。 */
    private static Metric beforeMetric(SemanticModel model, String metric, String before) {
        Metric m = model.metric(metric).orElseThrow();
        String key = "replay_before";
        while (model.metric(key).isPresent()) {
            key += "_x";
        }
        return new Metric(
                key,
                m.name(),
                m.synonyms(),
                m.description(),
                m.domain(),
                m.type(),
                m.unit(),
                m.format(),
                m.polarity(),
                before,
                m.owner(),
                m.dependsOn(),
                m.offline());
    }

    private static MetricCaliber caliberOf(Metric metric, MetricCaliber c) {
        return new MetricCaliber(
                metric.key() + "@v" + c.version(),
                metric.key(),
                c.version(),
                c.dataset(),
                c.aggregation(),
                c.numerator(),
                c.denominator(),
                c.filters(),
                c.timeField(),
                c.additivity(),
                c.scenario(),
                c.effectiveFrom(),
                c.effectiveTo(),
                c.status(),
                c.approver(),
                c.expression(),
                c.replaces(),
                c.nonAdditive(),
                c.conversion());
    }

    /** 每行一个取值。名称相同的行是不同的取值，不能合并。 */
    private static List<Replay.Compared> pairs(QueryResult r, String metric) {
        String label = column(r, "dimension");
        String before =
                r.columns().stream()
                        .filter(c -> "metric".equals(c.role()) && !metric.equals(c.name()))
                        .map(OutputColumn::name)
                        .findFirst()
                        .orElse(null);
        List<Replay.Compared> out = new ArrayList<>();
        for (Map<String, Object> row : r.rows()) {
            out.add(
                    Replay.Compared.of(
                            String.valueOf(row.get(label)),
                            before == null ? null : number(row.get(before)),
                            number(row.get(metric))));
        }
        return out;
    }

    private static String column(QueryResult r, String role) {
        return r.columns().stream()
                .filter(c -> role.equals(c.role()))
                .map(OutputColumn::name)
                .findFirst()
                .orElseThrow();
    }

    private static @Nullable Double number(@Nullable Object v) {
        return v instanceof Number n ? n.doubleValue() : null;
    }

    private static SemanticQuery query(
            List<MetricRef> metrics, List<DimensionRef> dims, TimeSpec time) {
        return new SemanticQuery(
                SemanticQuery.VERSION,
                null,
                metrics,
                List.of(),
                dims,
                null,
                null,
                time,
                List.of(),
                null,
                NO_CACHE);
    }

    private static Map<String, Double> values(QueryResult r) {
        String value = column(r, "metric");
        Map<String, Double> out = new LinkedHashMap<>();
        for (Map<String, Object> row : r.rows()) {
            Object period = row.get("period");
            String key = period == null ? "近" + WEEKS + "周" : String.valueOf(period);
            out.put(key, number(row.get(value)));
        }
        return out;
    }

    private static List<Replay.Compared> rows(
            Map<String, Double> before, Map<String, Double> after) {
        Set<String> labels = new LinkedHashSet<>(after.keySet());
        labels.addAll(before.keySet());
        List<Replay.Compared> out = new ArrayList<>();
        for (String label : labels) {
            out.add(Replay.Compared.of(label, before.get(label), after.get(label)));
        }
        return out;
    }
}
