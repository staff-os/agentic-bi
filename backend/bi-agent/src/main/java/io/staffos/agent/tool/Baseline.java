package io.staffos.agent.tool;

import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.SemanticQuery.OrderBy;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.result.QueryResult;
import io.staffos.query.time.ResolvedTime;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Whether the data reaches back far enough for a comparison with the period before. A long rolling
 * range looks back twice its length, and a baseline that is only partly there reads as a sharp
 * rise.
 */
public final class Baseline {
  /** Days before the baseline that may hold the data showing that history goes back that far. */
  private static final int LOOKBACK = 31;

  private Baseline() {}

  /**
   * What is missing from the baseline, e.g. 对比期（2026-06-01 ~ 2026-08-31）从 2026-08-17 才有数据; null
   * when the data covers it. The question's filters are left out: a value that sold nothing for a
   * while is not missing data.
   */
  public static @Nullable String gap(
      QueryService queries, String metric, @Nullable ResolvedTime time, Scope scope) {
    ResolvedTime.Period base = time == null ? null : time.compare().get(TimeSpec.POP);
    if (base == null) {
      return null;
    }
    LocalDate start = base.start();
    if (hasData(run(queries, metric, null, start.minusDays(LOOKBACK), start, scope), metric)) {
      return null;
    }
    QueryResult first = run(queries, metric, "day", start, base.end(), scope);
    String period = "对比期（" + start + " ~ " + base.end() + "）";
    return hasData(first, metric)
        ? period + "从 " + first.rows().getFirst().get("period") + " 才有数据"
        : period + "没有数据";
  }

  /** 对比期早于数据起点时，变化率没有意义，必须和数字一起说明。对比期完整时为空文本。 */
  public static String note(
      QueryService queries, SemanticQuery query, QueryResult r, SemanticModel model, Scope scope) {
    StringBuilder note = new StringBuilder();
    for (MetricRef m : query.metrics()) {
      String gap = gap(queries, m.metric(), r.lineage().resolvedTime(), scope);
      if (gap != null) {
        String name = model.metric(m.metric()).map(Metric::name).orElse(m.metric());
        note.append(name).append("的").append(gap).append("，环比仅供参考。");
      }
    }
    return note.toString();
  }

  private static boolean hasData(QueryResult r, String metric) {
    return !r.rows().isEmpty()
        && r.rows().getFirst().get(metric) instanceof Number n
        && n.doubleValue() != 0;
  }

  private static QueryResult run(
      QueryService queries,
      String metric,
      @Nullable String grain,
      LocalDate start,
      LocalDate end,
      Scope scope) {
    return queries.execute(
        new SemanticQuery(
            SemanticQuery.VERSION,
            null,
            List.of(MetricRef.of(metric)),
            List.of(),
            List.of(),
            null,
            null,
            new TimeSpec(null, grain, TimeRange.absolute(start, end), List.of(), null, null),
            grain == null ? List.of() : List.of(new OrderBy("period", false)),
            grain == null ? null : 1,
            null),
        scope);
  }
}
