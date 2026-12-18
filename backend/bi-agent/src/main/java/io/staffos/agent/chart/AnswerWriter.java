package io.staffos.agent.chart;

import io.staffos.agent.tool.Fmt;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.result.QueryResult;
import java.util.List;
import java.util.Map;

/** One-sentence answer from a query result, written from the numbers only. */
public final class AnswerWriter {

  public String write(QueryResult r) {
    if (r.rows().isEmpty()) {
      return "没有查到数据（可能是时间范围内无数据，或你的数据权限不覆盖这些数据）。";
    }
    List<OutputColumn> metrics =
        r.columns().stream().filter(c -> "metric".equals(c.role())).toList();
    List<OutputColumn> dims =
        r.columns().stream()
            .filter(c -> "dimension".equals(c.role()) || "time".equals(c.role()))
            .toList();
    OutputColumn m = metrics.get(0);
    String format = m.format() == null ? "number" : m.format();
    if (dims.isEmpty()) {
      Map<String, Object> row = r.rows().get(0);
      StringBuilder sb = new StringBuilder();
      for (OutputColumn c : metrics) {
        if (sb.length() > 0) {
          sb.append("，");
        }
        sb.append(c.label()).append(" ").append(value(row.get(c.name()), c));
      }
      r.columns().stream()
          .filter(c -> "compare".equals(c.role()))
          .forEach(c -> {
            Object v = row.get(c.name());
            if (v instanceof Number n) {
              sb.append("，")
                  .append(c.label())
                  .append(" ")
                  .append(
                      c.name().endsWith("_diff")
                          ? Fmt.points(n.doubleValue())
                          : Fmt.change(n.doubleValue()));
            }
          });
      return sb.append("。").toString();
    }
    OutputColumn d = dims.get(0);
    if ("time".equals(d.role())) {
      Map<String, Object> last = r.rows().get(r.rows().size() - 1);
      return String.format(
          "共 %d 个%s，最近一期（%s）%s %s。",
          r.rowCount(), d.label(), last.get(d.name()), m.label(), value(last.get(m.name()), m));
    }
    Map<String, Object> best = r.rows().get(0);
    for (Map<String, Object> row : r.rows()) {
      if (num(row.get(m.name())) > num(best.get(m.name()))) {
        best = row;
      }
    }
    return String.format(
        "共 %d 个%s，%s最高的是「%s」（%s）。",
        r.rowCount(),
        d.label(),
        m.label(),
        best.get(d.name()),
        Fmt.number(num(best.get(m.name())), format));
  }

  private static String value(Object v, OutputColumn c) {
    return v instanceof Number n
        ? Fmt.number(n.doubleValue(), c.format() == null ? "number" : c.format())
        : "—";
  }

  private static double num(Object v) {
    return v instanceof Number n ? n.doubleValue() : Double.NEGATIVE_INFINITY;
  }
}
