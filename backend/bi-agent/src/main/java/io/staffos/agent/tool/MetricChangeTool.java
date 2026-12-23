package io.staffos.agent.tool;

import io.staffos.query.QueryService;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.result.QueryResult;
import io.staffos.query.time.ResolvedTime;
import io.staffos.review.Evidence;
import io.staffos.skill.BuiltinTools;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compares a metric with its comparison period. Metrics change by ratio, except percentages, which
 * change by difference (percentage points). Below the threshold the change is "not significant"
 * and, when the step asks for it, the plan stops there.
 */
public final class MetricChangeTool implements AnalysisTool {
  private final QueryService queries;
  private final double ratioThreshold;
  private final double pointThreshold;

  public MetricChangeTool(QueryService queries, double ratioThreshold, double pointThreshold) {
    this.queries = queries;
    this.ratioThreshold = ratioThreshold;
    this.pointThreshold = pointThreshold;
  }

  @Override
  public String name() {
    return BuiltinTools.METRIC_CHANGE;
  }

  @Override
  public ToolOutput run(ToolCall call) {
    String metric = call.required("metric");
    TimeRange range = call.range();
    String compare = call.param("compare", "wow");
    SemanticQuery q =
        new SemanticQuery(
            SemanticQuery.VERSION,
            null,
            List.of(MetricRef.of(metric)),
            List.of(),
            List.of(),
            call.filters(),
            null,
            new TimeSpec(null, null, range, List.of(compare), null, null),
            List.of(),
            null,
            null);
    QueryResult r = queries.execute(q, call.scope());
    Map<String, Object> row = r.rows().get(0);
    OutputColumn mcol =
        r.columns().stream().filter(c -> c.name().equals(metric)).findFirst().orElseThrow();
    String format = mcol.format() == null ? "number" : mcol.format();
    boolean diff = row.containsKey(metric + "_" + compare + "_diff");
    // 不可加的指标不都是百分比，客单价、去重人数仍按比例比较。
    boolean points = diff && "percent".equals(format);
    double current = num(row.get(metric));
    double previous = num(row.get(metric + "_" + compare + "_prev"));
    String column = metric + "_" + compare;
    double change =
        points
            ? num(row.get(column + "_diff"))
            : diff ? rate(current, previous) : num(row.get(column));
    Baseline.Gap gap = Baseline.gap(queries, q, metric, compare, r, call.scope());
    boolean significant =
        gap == null && Math.abs(change) >= (points ? pointThreshold : ratioThreshold);
    String label = mcol.label();
    String changeText = points ? Fmt.points(change) : Fmt.change(change);
    // 滚动周期没有约定俗成的起止日，写明实际比较的两段日期。具体日期的名称已经写明本期。
    ResolvedTime time = r.lineage().resolvedTime();
    ResolvedTime.Period base = time == null ? null : time.compare().get(compare);
    boolean rolling = range.n() != null && time != null && base != null;
    boolean stated = rolling || range.start() != null && base != null;
    String summary =
        String.format(
            "%s%s为 %s，对比期%s %s，%s %s%s",
            Fmt.range(range) + (rolling ? dates(time.start(), time.end()) : ""),
            label,
            Fmt.number(current, format),
            stated ? dates(base.start(), base.end()) : "",
            Fmt.number(previous, format),
            Fmt.compare(compare),
            changeText,
            significant ? "" : "（变化不显著）");
    if (gap != null) {
      summary =
          String.format(
              "%s%s%s为 %s，%s，无法判断变化",
              Fmt.range(range),
              rolling ? dates(time.start(), time.end()) : "",
              label,
              Fmt.number(current, format),
              gap.text());
    }
    Map<String, Object> evidenceRow = new LinkedHashMap<>();
    evidenceRow.put("metric", metric);
    evidenceRow.put("current", current);
    evidenceRow.put("previous", previous);
    evidenceRow.put("change", gap == null ? change : null);
    Evidence evidence =
        new Evidence(
            call.nodeId(),
            label + " " + Fmt.compare(compare),
            List.of("metric", "current", "previous", "change"),
            List.of(evidenceRow),
            false,
            r.lineage().queryFingerprint(),
            Fmt.period(r.lineage().resolvedTime()));
    Map<String, Object> data = new LinkedHashMap<>(evidenceRow);
    data.put("change", change);
    data.put("label", label);
    data.put("format", format);
    data.put("points", points);
    data.put("significant", significant);
    data.put("comparable", gap == null);
    data.put("range", range);
    data.put("compare", compare);
    data.put("calibers", r.lineage().calibers());
    data.put("lineage", r.lineage());
    data.put("sql", r.sql());
    data.put("freshness", r.freshness());
    boolean halt = !significant && Boolean.parseBoolean(call.param("halt_if_flat", "false"));
    return new ToolOutput(summary, evidence, data, halt);
  }

  private static double rate(double current, double previous) {
    return previous == 0 ? 0 : (current - previous) / Math.abs(previous);
  }

  private static String dates(LocalDate start, LocalDate end) {
    return "（" + start + " ~ " + end + "）";
  }

  static double num(Object v) {
    return v instanceof Number n ? n.doubleValue() : 0;
  }
}
