package io.staffos.agent.chart;

import io.staffos.agent.tool.Fmt;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.result.QueryResult;
import java.util.List;
import java.util.Map;

/** One-sentence answer from a query result, written from the numbers only. */
public final class AnswerWriter {

  public String write(QueryResult r) {
    return write(r, r.rows());
  }

  /**
   * As {@link #write(QueryResult, io.staffos.query.QueryService, io.staffos.common.Scope)}.
   *
   * @param limited whether groups were left out by a limit on a metric
   * @param lowest 问的是最少、最低的分组
   */
  public String write(
      QueryResult r,
      io.staffos.query.QueryService queries,
      io.staffos.common.Scope scope,
      boolean limited,
      boolean lowest) {
    if (limited && r.rows().isEmpty()) {
      return "没有符合数值条件的数据（也可能是时间范围内无数据，或你的数据权限不覆盖这些数据）。";
    }
    String text = lowest ? lowest(r) : null;
    return text != null ? text : write(r, queries, scope);
  }

  /** 问「最少的是哪个」时说最小值。不是单一分组时返回 null，按一般写法描述。 */
  private static @org.jspecify.annotations.Nullable String lowest(QueryResult r) {
    List<OutputColumn> dims =
        r.columns().stream()
            .filter(c -> "dimension".equals(c.role()) || "time".equals(c.role()))
            .toList();
    if (dims.size() != 1 || "time".equals(dims.getFirst().role())) {
      return null;
    }
    OutputColumn m = ChartAdvisor.asked(r).getFirst();
    OutputColumn d = dims.getFirst();
    return r.rows().stream()
        .filter(row -> row.get(m.name()) instanceof Number)
        .min(java.util.Comparator.comparingDouble(row -> num(row.get(m.name()))))
        .map(row ->
            String.format(
                "共 %d 个%s，%s最低的是「%s」（%s）。",
                r.rowCount(),
                d.label(),
                m.label(),
                java.util.Objects.toString(row.get(d.name()), "未分类"),
                value(row.get(m.name()), m)))
        .orElse(null);
  }

  /** 预览只保留前若干行。统计分组时优先使用已按调用人权限过滤并脱敏的完整结果。 */
  public String write(
      QueryResult r, io.staffos.query.QueryService queries, io.staffos.common.Scope scope) {
    if (r.rowCount() > r.rows().size()
        && r.columns().stream()
                .filter(c -> "dimension".equals(c.role()) || "time".equals(c.role()))
                .count()
            > 1) {
      try {
        return write(r, queries.result(r.resultId(), scope).rows());
      } catch (io.staffos.common.BiException ex) {
        // 缓存中的结果可能已被淘汰，只描述当前预览。
        return write(r);
      }
    }
    return write(r);
  }

  private String write(QueryResult r, List<Map<String, Object>> details) {
    // 只有合计时，没有数据也会返回一行空值。
    if (r.columns().stream()
        .filter(c -> "metric".equals(c.role()))
        .allMatch(c -> r.rows().stream().allMatch(row -> row.get(c.name()) == null))) {
      return "没有查到数据（可能是时间范围内无数据，或你的数据权限不覆盖这些数据）。";
    }
    List<OutputColumn> metrics =
        r.columns().stream().filter(c -> "metric".equals(c.role())).toList();
    List<OutputColumn> dims =
        r.columns().stream()
            .filter(c -> "dimension".equals(c.role()) || "time".equals(c.role()))
            .toList();
    List<OutputColumn> asked = ChartAdvisor.asked(r);
    OutputColumn m = asked.get(0);
    String format = m.format() == null ? "number" : m.format();
    if (dims.isEmpty()) {
      Map<String, Object> row = r.rows().get(0);
      StringBuilder sb = new StringBuilder();
      List<OutputColumn> shown = new java.util.ArrayList<>(metrics);
      asked.stream().filter(c -> !metrics.contains(c)).forEach(shown::add);
      for (OutputColumn c : shown) {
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
    if (dims.size() > 1) {
      return grouped(r, dims, m, details);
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
    if (!(best.get(m.name()) instanceof Number)) {
      return String.format("共 %d 个%s，%s没有可比较的数值。", r.rowCount(), d.label(), m.label());
    }
    return String.format(
        "共 %d 个%s，%s最高的是「%s」（%s）。",
        r.rowCount(),
        d.label(),
        m.label(),
        best.get(d.name()),
        Fmt.number(num(best.get(m.name())), format));
  }

  /** 多维结果的行数是组合数，各维度分别去重，峰值保留整组坐标。 */
  private static String grouped(
      QueryResult result,
      List<OutputColumn> dimensions,
      OutputColumn metric,
      List<Map<String, Object>> rows) {
    var counts = new java.util.StringJoiner("、");
    for (var dim : dimensions) {
      long count = rows.stream().map(row -> row.get(dim.name())).distinct().count();
      counts.add(count + ("time".equals(dim.role()) ? " " : " 个") + dim.label());
    }
    String summary =
        (result.truncated() || result.rowCount() > rows.size() ? "当前展示" : "共")
            + counts
            + "，"
            + rows.size()
            + " 条记录"
            + (rows.size() > result.rows().size() ? "（预览前 " + result.rows().size() + " 条）" : "");
    var peak =
        rows.stream()
            .filter(row -> row.get(metric.name()) instanceof Number)
            .max(java.util.Comparator.comparingDouble(row -> num(row.get(metric.name()))));
    if (peak.isEmpty()) {
      return summary + "。";
    }
    var best = peak.get();
    var location = new java.util.StringJoiner("、");
    for (var dim : dimensions) {
      location.add(dim.label() + " " + java.util.Objects.toString(best.get(dim.name()), "未分类"));
    }
    return summary
        + "。"
        + metric.label()
        + "最高的是「"
        + location
        + "」（"
        + value(best.get(metric.name()), metric)
        + "）。";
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
