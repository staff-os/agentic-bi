package io.staffos.agent.chart;

import io.staffos.query.compile.OutputColumn;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Picks a chart from the result's shape: one row without dimensions is a KPI card; a time column is
 * a line chart (split by the first dimension); one dimension is a bar chart; anything wider is a
 * table.
 */
public final class ChartAdvisor {

    /**
     * The columns the question is about: shares, daily averages or a ratio when asked for, else
     * metrics.
     */
    public static List<OutputColumn> asked(QueryResult r) {
        List<OutputColumn> calculated =
                r.columns().stream()
                        .filter(c -> "derived".equals(c.role()))
                        .filter(c ->
                                c.ref() != null
                                        && (c.ref().matches("expr:(?:share|daily|ratio)\\(.*")
                                                || (c.name().equals("per_quantity")
                                                                || c.name()
                                                                        .startsWith("converted_"))
                                                        && c.unit() != null
                                                || differenceRatio(c)
                                                || c.name().equals("calculated_value")
                                                        && c.ref()
                                                                .matches(
                                                                        "expr:[\\p{L}\\p{N}_]+"
                                                                            + " [*+-]"
                                                                            + " [\\p{L}\\p{N}_]+")))
                        .toList();
        return calculated.isEmpty()
                ? r.columns().stream().filter(c -> "metric".equals(c.role())).toList()
                : calculated;
    }

    /** 百分比格式由编译器按同单位、已绑定的差额表达式核验。 */
    static boolean differenceRatio(OutputColumn column) {
        return "derived".equals(column.role())
                && "calculated_value".equals(column.name())
                && "percent".equals(column.format())
                && column.ref() != null
                && column.ref().startsWith("expr:(");
    }

    /** The change a result is ranked by, or null when it is ranked by something else. */
    static @Nullable OutputColumn rankedChange(QueryResult r, SemanticQuery query) {
        if (query.orderBy().isEmpty() || query.limit() == null) {
            return null;
        }
        String by = query.orderBy().getFirst().field();
        return r.columns().stream()
                .filter(c -> c.name().equals(by))
                .filter(c ->
                        "compare".equals(c.role())
                                || c.ref() != null && c.ref().startsWith("expr:delta("))
                .findFirst()
                .orElse(null);
    }

    /** Whether periods are ordered by a figure (哪天GMV最高) and not by time. */
    static boolean ranksPeriods(SemanticQuery query) {
        TimeSpec time = query.time();
        return time != null
                && time.grain() != null
                && !query.orderBy().isEmpty()
                && !"period".equals(query.orderBy().getFirst().field());
    }

    /**
     * As {@link #advise(QueryResult)}, showing the change when the question ranks by it. Periods out
     * of time order cannot be joined by a line, so a ranking of them is a table.
     */
    public ChartSpec advise(QueryResult r, SemanticQuery query) {
        ChartSpec chart = advise(r);
        if (chart.type().equals("line") && ranksPeriods(query)) {
            return new ChartSpec("table", null, chart.y(), null, chart.percent());
        }
        OutputColumn change = rankedChange(r, query);
        return change == null || !chart.type().equals("bar")
                ? chart
                : new ChartSpec(
                        chart.type(),
                        chart.x(),
                        List.of(change.name()),
                        chart.series(),
                        "percent".equals(change.format()));
    }

    public ChartSpec advise(QueryResult r) {
        List<OutputColumn> dims =
                r.columns().stream().filter(c -> "dimension".equals(c.role())).toList();
        List<OutputColumn> asked = asked(r);
        List<String> metrics = asked.stream().map(OutputColumn::name).toList();
        boolean percent = asked.stream().allMatch(c -> "percent".equals(c.format()));
        boolean time = r.columns().stream().anyMatch(c -> "time".equals(c.role()));
        if (time && dims.size() <= 1) {
            return new ChartSpec(
                    "line", "period", metrics, dims.isEmpty() ? null : dims.get(0).name(), percent);
        }
        if (dims.isEmpty() && r.rows().size() <= 1) {
            return new ChartSpec("kpi", null, metrics, null, percent);
        }
        if (dims.size() == 1 && !time) {
            return new ChartSpec("bar", dims.get(0).name(), metrics, null, percent);
        }
        return new ChartSpec("table", null, metrics, null, percent);
    }
}
