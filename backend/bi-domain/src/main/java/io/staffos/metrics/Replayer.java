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

    private static final Comparator<Replay.Compared> LARGEST_FIRST =
            Comparator.comparingDouble(Replayer::difference)
                    .reversed()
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
        Map<String, Double> weeksAfter = weekly(model, metric, after, scope);
        Map<String, Double> weeksBefore =
                before == null ? Map.of() : weekly(model, metric, before, scope);
        List<Replay.Compared> weeks = rows(weeksBefore, weeksAfter);
        List<Replay.Compared> split = List.of();
        Replay.Coverage coverage = null;
        if (dimension != null) {
            Split a = byDimension(model, metric, after, dimension, scope);
            Split b =
                    before == null
                            ? new Split(Map.of(), false)
                            : byDimension(model, metric, before, dimension, scope);
            List<Replay.Compared> all = rows(b.values(), a.values());
            coverage = new Replay.Coverage(all.size(), a.truncated() || b.truncated());
            split =
                    all.stream()
                            // 结果被截断的一侧没有某个取值，可能只是没有读到，不能当作没有数据。
                            .filter(r -> a.knows(r.label()) && b.knows(r.label()))
                            .sorted(LARGEST_FIRST)
                            .limit(SPLIT_ROWS)
                            .toList();
        }
        return new Replay(weeks, dimension, split, coverage, scope.userId(), clock.instant());
    }

    /**
     * 一个口径按维度拆开的值。
     *
     * @param truncated 结果达到行数上限，可能还有取值没有读到
     */
    private record Split(Map<String, Double> values, boolean truncated) {
        /** 能否确定这个取值有没有数据。 */
        boolean knows(String label) {
            return !truncated || values.containsKey(label);
        }
    }

    /** 新旧差值，没有数据的一侧按 0 计。 */
    private static double difference(Replay.Compared r) {
        double before = r.before() == null ? 0 : r.before();
        double after = r.after() == null ? 0 : r.after();
        return Math.abs(after - before);
    }

    /** The metric's weekly values under its current caliber. */
    List<Replay.Compared> trend(SemanticModel model, String metric, Scope scope) {
        return rows(Map.of(), weekly(model, metric, null, scope));
    }

    private Map<String, Double> weekly(
            SemanticModel model, String metric, @Nullable String caliber, Scope scope) {
        TimeSpec time =
                new TimeSpec(
                        null,
                        "week",
                        TimeRange.relative("last_n_weeks", WEEKS),
                        List.of(),
                        null,
                        null);
        QueryResult r = queries.execute(query(metric, caliber, List.of(), time), model, scope);
        return values(r, "period");
    }

    private Split byDimension(
            SemanticModel model, String metric, String caliber, String dimension, Scope scope) {
        TimeSpec time =
                new TimeSpec(
                        null, null, TimeRange.relative("last_week", null), List.of(), null, null);
        // execute 只返回预览行，两个口径各自的前几行可能不是同一批取值，须取全部行再配对。
        QueryResult r =
                queries.allRows(
                        query(metric, caliber, List.of(DimensionRef.of(dimension)), time),
                        model,
                        scope);
        String column =
                r.columns().stream()
                        .filter(c -> "dimension".equals(c.role()))
                        .map(OutputColumn::name)
                        .findFirst()
                        .orElse(dimension);
        return new Split(values(r, column), r.truncated());
    }

    private static SemanticQuery query(
            String metric, @Nullable String caliber, List<DimensionRef> dims, TimeSpec time) {
        return new SemanticQuery(
                SemanticQuery.VERSION,
                null,
                List.of(new MetricRef(metric, caliber, null)),
                List.of(),
                dims,
                null,
                null,
                time,
                List.of(),
                null,
                NO_CACHE);
    }

    private static Map<String, Double> values(QueryResult r, String keyColumn) {
        String value =
                r.columns().stream()
                        .filter(c -> "metric".equals(c.role()))
                        .map(OutputColumn::name)
                        .findFirst()
                        .orElseThrow();
        Map<String, Double> out = new LinkedHashMap<>();
        for (Map<String, Object> row : r.rows()) {
            Object v = row.get(value);
            out.put(
                    String.valueOf(row.get(keyColumn)),
                    v instanceof Number n ? n.doubleValue() : null);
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
