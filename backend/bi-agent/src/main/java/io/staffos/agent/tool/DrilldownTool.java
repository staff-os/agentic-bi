package io.staffos.agent.tool;

import io.staffos.query.QueryService;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import io.staffos.review.Evidence;
import io.staffos.skill.BuiltinTools;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Breaks a change down by one dimension. For additive metrics each value's contribution is its
 * change divided by the total change; ratio metrics are ranked by their own difference.
 */
public final class DrilldownTool implements AnalysisTool {
  private final QueryService queries;

  public DrilldownTool(QueryService queries) {
    this.queries = queries;
  }

  @Override
  public String name() {
    return BuiltinTools.DIMENSION_DRILLDOWN;
  }

  @Override
  public ToolOutput run(ToolCall call) {
    String metric = call.required("metric");
    String dimension = call.required("dimension");
    String range = call.param("range", "last_week");
    String compare = call.param("compare", "wow");
    SemanticQuery q =
        new SemanticQuery(
            SemanticQuery.VERSION,
            null,
            List.of(MetricRef.of(metric)),
            List.of(),
            List.of(DimensionRef.of(dimension)),
            call.filters(),
            null,
            new TimeSpec(
                null, null, TimeSpec.TimeRange.relative(range, null), List.of(compare), null, null),
            List.of(),
            200,
            null);
    QueryResult r = queries.execute(q, call.scope());
    String dimCol = r.columns().get(0).name();
    String dimLabel = r.columns().get(0).label();
    OutputColumn mcol =
        r.columns().stream().filter(c -> c.name().equals(metric)).findFirst().orElseThrow();
    String format = mcol.format() == null ? "number" : mcol.format();
    boolean points =
        r.columns().stream().anyMatch(c -> c.name().equals(metric + "_" + compare + "_diff"));
    List<Map<String, Object>> rows = new ArrayList<>();
    double total = 0;
    for (Map<String, Object> row : r.rows()) {
      double cur = MetricChangeTool.num(row.get(metric));
      double prev = MetricChangeTool.num(row.get(metric + "_" + compare + "_prev"));
      double delta =
          points ? MetricChangeTool.num(row.get(metric + "_" + compare + "_diff")) : cur - prev;
      total += delta;
      Map<String, Object> e = new LinkedHashMap<>();
      e.put(dimCol, String.valueOf(row.get(dimCol)));
      e.put("current", cur);
      e.put("previous", prev);
      e.put("delta", delta);
      rows.add(e);
    }
    double sum = total;
    boolean down = total < 0;
    if (!points && Math.abs(sum) > 1e-9) {
      rows.forEach(e -> e.put("contribution", (double) e.get("delta") / sum));
    }
    rows.sort(Comparator.comparingDouble((Map<String, Object> e) -> (double) e.get("delta")));
    if (!down) {
      java.util.Collections.reverse(rows);
    }
    List<String> columns = new ArrayList<>(List.of(dimCol, "current", "previous", "delta"));
    if (!points) {
      columns.add("contribution");
    }
    Evidence evidence =
        new Evidence(
            call.nodeId(),
            mcol.label() + " 按" + dimLabel + "拆解",
            columns,
            rows,
            false,
            r.lineage().queryFingerprint());
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("dimension", dimension);
    data.put("column", dimCol);
    data.put("dimensionLabel", dimLabel);
    data.put("points", points);
    data.put("format", format);
    data.put("lineage", r.lineage());
    data.put("sql", r.sql());
    data.put("freshness", r.freshness());
    data.put("notes", r.notes());
    if (rows.isEmpty()) {
      return new ToolOutput("按" + dimLabel + "拆解没有数据", evidence, data, false);
    }
    Map<String, Object> top = rows.get(0);
    data.put("top", top.get(dimCol));
    data.put("topDelta", top.get("delta"));
    data.put("topContribution", top.get("contribution"));
    String deltaText =
        points
            ? Fmt.points((double) top.get("delta"))
            : Fmt.number((double) top.get("delta"), format);
    String summary =
        top.get("contribution") instanceof Double c
            ? String.format(
                "按%s看，「%s」贡献了 %.1f%% 的变化（%s）", dimLabel, top.get(dimCol), c * 100, deltaText)
            : String.format("按%s看，「%s」变化最大（%s）", dimLabel, top.get(dimCol), deltaText);
    return new ToolOutput(summary, evidence, data, false);
  }
}
