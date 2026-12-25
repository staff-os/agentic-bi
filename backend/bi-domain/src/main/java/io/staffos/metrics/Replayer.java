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
        if (dimension != null) {
            Map<String, Double> a = byDimension(model, metric, after, dimension, scope);
            Map<String, Double> b =
                    before == null
                            ? Map.of()
                            : byDimension(model, metric, before, dimension, scope);
            split = rows(b, a);
        }
        return new Replay(weeks, dimension, split, scope.userId(), clock.instant());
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

    private Map<String, Double> byDimension(
            SemanticModel model, String metric, String caliber, String dimension, Scope scope) {
        TimeSpec time =
                new TimeSpec(
                        null, null, TimeRange.relative("last_week", null), List.of(), null, null);
        QueryResult r =
                queries.execute(
                        query(metric, caliber, List.of(DimensionRef.of(dimension)), time),
                        model,
                        scope);
        String column =
                r.columns().stream()
                        .filter(c -> "dimension".equals(c.role()))
                        .map(OutputColumn::name)
                        .findFirst()
                        .orElse(dimension);
        return values(r, column);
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
