package io.staffos.analysis;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.staffos.common.Copies;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * What a user picked in the analysis workbench. The layout, not a result, is what an analysis
 * saves: opening it runs the query again under the viewer's permissions.
 *
 * @param dataset dataset the field panel was narrowed to, or null for all
 * @param metrics metric keys, 1 to {@value #MAX_METRICS}
 * @param rows row dimensions, at most {@value #MAX_ROWS}
 * @param column dimension spread across columns (or chart series), or null
 * @param time time grain, range and comparison
 * @param filters dimension filters, applied before aggregation
 * @param conditions conditions on aggregated metric values
 * @param sort sort field, or null for the default order
 * @param limit rows to return
 * @param total whether to add a grand total row
 * @param chart chart type, {@code auto} to let the workbench choose
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AnalysisLayout(
        @Nullable String dataset,
        List<String> metrics,
        List<String> rows,
        @Nullable String column,
        LayoutTime time,
        List<LayoutFilter> filters,
        List<LayoutCondition> conditions,
        @Nullable LayoutSort sort,
        int limit,
        boolean total,
        String chart,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Calculation> calculations) {
    public record Calculation(
            String label, String metric, String op, List<String> by, @Nullable Integer window) {
        public Calculation {
            by = Copies.list(by);
        }
    }

    public static final int MAX_METRICS = 10;
    public static final int MAX_ROWS = 3;
    public static final int MAX_FILTERS = 20;
    public static final int MAX_VALUES = 500;
    public static final int MAX_CONDITIONS = 5;
    public static final int DEFAULT_LIMIT = 100;
    public static final List<Integer> LIMITS = List.of(10, 20, 50, 100, 500, 1000);
    public static final List<String> GRAINS = List.of("day", "week", "month", "quarter", "year");
    public static final Set<String> COMPARES = Set.of("yoy", "mom", "wow", "pop");
    public static final Set<String> FILTER_OPS = Set.of("in", "not_in", "like");
    public static final Set<String> CONDITION_OPS = Set.of("gt", "gte", "lt", "lte", "between");
    public static final List<String> CHARTS =
            List.of("auto", "table", "pivot", "kpi", "bar", "hbar", "stacked", "line", "pie");

    /** Name of the time column in results, usable as a sort field. */
    public static final String PERIOD = "period";

    public AnalysisLayout {
        calculations = Copies.list(calculations);
        metrics = Copies.list(metrics);
        rows = Copies.list(rows);
        time = time == null ? LayoutTime.NONE : time;
        filters = Copies.list(filters);
        conditions = Copies.list(conditions);
        limit = limit <= 0 ? DEFAULT_LIMIT : limit;
        chart = chart == null || chart.isBlank() ? "auto" : chart;
    }

    /** The dimensions in query order: rows, then the column dimension. */
    public List<String> dimensions() {
        if (column == null) {
            return rows;
        }
        List<String> out = new java.util.ArrayList<>(rows);
        out.add(column);
        return List.copyOf(out);
    }

    /** A copy with other metrics, dimensions, filters and conditions, the rest unchanged. */
    public AnalysisLayout with(
            List<String> metrics,
            List<String> rows,
            @Nullable String column,
            List<LayoutFilter> filters,
            List<LayoutCondition> conditions,
            @Nullable LayoutSort sort) {
        return new AnalysisLayout(
                dataset,
                metrics,
                rows,
                column,
                time,
                filters,
                conditions,
                sort,
                limit,
                total,
                chart,
                calculations.stream()
                        .filter(c ->
                                metrics.contains(c.metric())
                                        && c.by().stream()
                                                .allMatch(k ->
                                                        rows.contains(k)
                                                                || k.equals(column)
                                                                || PERIOD.equals(k)
                                                                        && time.grain() != null))
                        .toList());
    }

    /**
     * LayoutTime settings.
     *
     * @param grain split by day, week, month, quarter or year; null for one total
     * @param range time range; null for the engine's default (the last 30 days)
     * @param compare yoy, mom or wow; null for none. Not together with a grain
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LayoutTime(
            @Nullable String grain, @Nullable TimeRange range, @Nullable String compare) {
        public static final LayoutTime NONE = new LayoutTime(null, null, null);
    }

    /**
     * A dimension filter.
     *
     * @param dimension dimension key
     * @param op in, not_in or like
     * @param values values; one for like
     */
    public record LayoutFilter(String dimension, String op, List<String> values) {
        public LayoutFilter {
            values = Copies.list(values);
        }
    }

    /**
     * A condition on an aggregated metric value.
     *
     * @param metric one of the layout's metrics
     * @param op gt, gte, lt, lte or between
     * @param values one value, two for between
     */
    public record LayoutCondition(String metric, String op, List<Double> values) {
        public LayoutCondition {
            values = Copies.list(values);
        }
    }

    /**
     * LayoutSort order.
     *
     * @param by a metric, a dimension or {@value AnalysisLayout#PERIOD}
     * @param desc descending
     */
    public record LayoutSort(String by, boolean desc) {}
}
