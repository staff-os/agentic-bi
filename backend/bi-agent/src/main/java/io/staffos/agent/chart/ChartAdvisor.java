package io.staffos.agent.chart;

import io.staffos.query.compile.OutputColumn;
import io.staffos.query.result.QueryResult;
import java.util.List;

/**
 * Picks a chart from the result's shape: one row without dimensions is a KPI card; a time column is
 * a line chart (split by the first dimension); one dimension is a bar chart; anything wider is a
 * table.
 */
public final class ChartAdvisor {

  public ChartSpec advise(QueryResult r) {
    List<OutputColumn> dims =
        r.columns().stream().filter(c -> "dimension".equals(c.role())).toList();
    List<String> metrics =
        r.columns().stream()
            .filter(c -> "metric".equals(c.role()))
            .map(OutputColumn::name)
            .toList();
    boolean percent =
        r.columns().stream()
            .filter(c -> "metric".equals(c.role()))
            .allMatch(c -> "percent".equals(c.format()));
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
