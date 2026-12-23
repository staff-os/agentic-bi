package io.staffos.agent.tool;

import io.staffos.query.QueryService;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import io.staffos.review.Evidence;
import io.staffos.skill.BuiltinTools;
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
    String range = call.param("range", "last_week");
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
            new TimeSpec(
                null, null, TimeSpec.TimeRange.relative(range, null), List.of(compare), null, null),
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
    double change =
        points
            ? num(row.get(metric + "_" + compare + "_diff"))
            : diff
                ? previous == 0 ? 0 : (current - previous) / Math.abs(previous)
                : num(row.get(metric + "_" + compare));
    boolean significant = Math.abs(change) >= (points ? pointThreshold : ratioThreshold);
    String label = mcol.label();
    String changeText = points ? Fmt.points(change) : Fmt.change(change);
    String summary =
        String.format(
            "%s%s为 %s，对比期 %s，%s %s%s",
            Fmt.range(range),
            label,
            Fmt.number(current, format),
            Fmt.number(previous, format),
            Fmt.compare(compare),
            changeText,
            significant ? "" : "（变化不显著）");
    Map<String, Object> evidenceRow = new LinkedHashMap<>();
    evidenceRow.put("metric", metric);
    evidenceRow.put("current", current);
    evidenceRow.put("previous", previous);
    evidenceRow.put("change", change);
    Evidence evidence =
        new Evidence(
            call.nodeId(),
            label + " " + Fmt.compare(compare),
            List.of("metric", "current", "previous", "change"),
            List.of(evidenceRow),
            false,
            r.lineage().queryFingerprint());
    Map<String, Object> data = new LinkedHashMap<>(evidenceRow);
    data.put("label", label);
    data.put("format", format);
    data.put("points", points);
    data.put("significant", significant);
    data.put("range", range);
    data.put("compare", compare);
    data.put("calibers", r.lineage().calibers());
    data.put("lineage", r.lineage());
    data.put("sql", r.sql());
    data.put("freshness", r.freshness());
    boolean halt = !significant && Boolean.parseBoolean(call.param("halt_if_flat", "false"));
    return new ToolOutput(summary, evidence, data, halt);
  }

  static double num(Object v) {
    return v instanceof Number n ? n.doubleValue() : 0;
  }
}
