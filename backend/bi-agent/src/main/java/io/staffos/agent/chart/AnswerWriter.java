package io.staffos.agent.chart;

import io.staffos.agent.tool.Fmt;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.QueryResult;
import io.staffos.query.time.ResolvedTime;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** One-sentence answer from a query result, written from the numbers only. */
public final class AnswerWriter {

    public String write(QueryResult r) {
        return write(r, r.rows(), End.HIGHEST);
    }

    /**
     * As {@link #write(QueryResult, io.staffos.query.QueryService, io.staffos.common.Scope)}.
     *
     * @param query what was asked; a question about the lowest values is answered with the lowest
     * @param limited whether groups were left out by a limit on a metric
     */
    public String write(
            QueryResult r,
            SemanticQuery query,
            io.staffos.query.QueryService queries,
            io.staffos.common.Scope scope,
            boolean limited) {
        return limited && r.rows().isEmpty()
                ? "没有符合数值条件的数据（也可能是时间范围内无数据，或你的数据权限不覆盖这些数据）。"
                : write(
                        r,
                        queries,
                        scope,
                        new End(
                                lowest(r, query),
                                ChartAdvisor.rankedChange(r, query),
                                ChartAdvisor.ranksPeriods(query)));
    }

    /**
     * Which end of the groups to name.
     *
     * @param change the change the groups are ranked by; null when they are ranked by a figure
     * @param periods whether periods are ranked too, instead of listed in time order
     */
    private record End(boolean lowest, @Nullable OutputColumn change, boolean periods) {
        static final End HIGHEST = new End(false, null, false);
    }

    /** 从低到高排列第一个指标或两个指标的比例，说明问的是最低的一端。 */
    private static boolean lowest(QueryResult r, SemanticQuery query) {
        if (query.orderBy().isEmpty() || query.orderBy().getFirst().desc()) {
            return false;
        }
        String by = query.orderBy().getFirst().field();
        if (ChartAdvisor.rankedChange(r, query) != null) {
            return true;
        }
        return r.columns().stream()
                        .filter(c -> "metric".equals(c.role()))
                        .findFirst()
                        .filter(c -> c.name().equals(by))
                        .isPresent()
                || ChartAdvisor.asked(r).stream().anyMatch(c -> c.name().equals(by));
    }

    private static boolean ratio(OutputColumn c) {
        return "derived".equals(c.role()) && c.ref() != null && c.ref().startsWith("expr:ratio(");
    }

    /** 预览只保留前若干行。统计分组时优先使用已按调用人权限过滤并脱敏的完整结果。 */
    public String write(
            QueryResult r, io.staffos.query.QueryService queries, io.staffos.common.Scope scope) {
        return write(r, queries, scope, End.HIGHEST);
    }

    private String write(
            QueryResult r,
            io.staffos.query.QueryService queries,
            io.staffos.common.Scope scope,
            End end) {
        if (r.rowCount() > r.rows().size()) {
            try {
                return write(r, queries.result(r.resultId(), scope).rows(), end);
            } catch (io.staffos.common.BiException ex) {
                // 缓存中的结果可能已被淘汰，只描述当前预览。
                return write(r, r.rows(), end);
            }
        }
        return write(r, r.rows(), end);
    }

    private String write(QueryResult r, List<Map<String, Object>> details, End end) {
        // 只有合计时，没有数据也会返回一行空值。
        if (r.columns().stream()
                .filter(c -> "metric".equals(c.role()))
                .allMatch(c -> details.stream().allMatch(row -> row.get(c.name()) == null))) {
            return "没有查到数据（可能是时间范围内无数据，或你的数据权限不覆盖这些数据）。";
        }
        List<OutputColumn> metrics =
                r.columns().stream().filter(c -> "metric".equals(c.role())).toList();
        List<OutputColumn> dims =
                r.columns().stream()
                        .filter(c -> "dimension".equals(c.role()) || "time".equals(c.role()))
                        .toList();
        List<OutputColumn> asked = ChartAdvisor.asked(r);
        boolean lowest = end.lowest();
        OutputColumn change = end.change();
        OutputColumn m = change == null ? asked.get(0) : change;
        if ((ratio(m)
                        || ChartAdvisor.differenceRatio(m)
                        || m.name().equals("per_quantity") && "derived".equals(m.role()))
                && details.stream().allMatch(row -> row.get(m.name()) == null)) {
            return m.label() + " 无法计算：分母为 0，或者其中一个指标没有数据。";
        }
        if (change != null && details.stream().allMatch(row -> row.get(m.name()) == null)) {
            return m.label() + " 无法计算：对比期没有数据。";
        }
        if (dims.isEmpty()) {
            return totals(r, metrics, asked);
        }
        if (dims.size() > 1) {
            return grouped(r, dims, m, details, lowest);
        }
        return listed(r, dims.getFirst(), m, details, end);
    }

    /** 没有分组时只有一行，逐个写出数值和变化。 */
    private static String totals(
            QueryResult r, List<OutputColumn> metrics, List<OutputColumn> asked) {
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
                        sb.append("，").append(c.label()).append(" ").append(value(n, c));
                    }
                });
        return sb.append("。").toString();
    }

    /** 按一个维度或按时间列出的结果。 */
    private static String listed(
            QueryResult r,
            OutputColumn d,
            OutputColumn m,
            List<Map<String, Object>> details,
            End end) {
        boolean time = "time".equals(d.role());
        // 完整结果可能已被淘汰或截断，这时只能说明看到的部分。
        boolean partly = r.truncated() || r.rowCount() > details.size();
        String count =
                (r.truncated() ? "当前展示 " + details.size() : "共 " + r.rowCount()) + " 个" + d.label();
        if (time && !end.periods()) {
            Map<String, Object> last = details.getLast();
            return String.format(
                    partly ? "%s，当前只展示到 %s，这一期%s %s。" : "%s，最近一期（%s）%s %s。",
                    count,
                    last.get(d.name()),
                    m.label(),
                    value(last.get(m.name()), m));
        }
        var peak = end(details, m, end.lowest());
        if (peak.isEmpty()) {
            return count + "，" + m.label() + "没有可比较的数值。";
        }
        Map<String, Object> best = peak.get();
        return String.format(
                        "%s，%s%s的是「%s」（%s）。",
                        partly ? "当前展示的 " + details.size() + " 个" + d.label() + "中" : count,
                        m.label(),
                        end.lowest() ? "最低" : "最高",
                        java.util.Objects.toString(best.get(d.name()), "未分类"),
                        value(best.get(m.name()), m))
                + (time ? covered(r, d, best.get(d.name())) : "")
                + (end.change() == null ? moved(r, details, d) : "");
    }

    /** 本月才过了一半时，「哪个月最低」多半是本月，要写明只统计了哪几天。 */
    private static String covered(QueryResult r, OutputColumn d, @Nullable Object period) {
        ResolvedTime range = r.lineage().resolvedTime();
        LocalDate start = period == null ? null : date(period.toString());
        if (range == null || start == null) {
            return "";
        }
        LocalDate next =
                switch (String.valueOf(d.ref())) {
                    case "time:week" -> start.plusWeeks(1);
                    case "time:month" -> start.plusMonths(1);
                    case "time:quarter" -> start.plusMonths(3);
                    case "time:year" -> start.plusYears(1);
                    default -> start.plusDays(1);
                };
        LocalDate from = start.isBefore(range.start()) ? range.start() : start;
        LocalDate to = range.end().isBefore(next) ? range.end() : next.minusDays(1);
        return from.equals(start) && to.equals(next.minusDays(1))
                ? ""
                : "这一期只统计了 " + from + " 至 " + to + "。";
    }

    private static @Nullable LocalDate date(String text) {
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    /** 占比或比例和上一期相比，写明上升和下降最多的分组。 */
    private static String moved(QueryResult r, List<Map<String, Object>> rows, OutputColumn d) {
        OutputColumn change =
                r.columns().stream()
                        .filter(c -> "compare".equals(c.role()))
                        .filter(c -> c.ref() != null && c.ref().startsWith("expr:"))
                        .findFirst()
                        .orElse(null);
        if (change == null) {
            return "";
        }
        List<String> parts = new java.util.ArrayList<>();
        for (boolean lowest : List.of(false, true)) {
            end(rows, change, lowest)
                    .filter(row -> {
                        double v = ((Number) row.get(change.name())).doubleValue();
                        return lowest ? v < 0 : v > 0;
                    })
                    .ifPresent(row ->
                            parts.add(
                                    (lowest ? "下降" : "上升")
                                            + "最多的是「"
                                            + java.util.Objects.toString(row.get(d.name()), "未分类")
                                            + "」（"
                                            + value(row.get(change.name()), change)
                                            + "）"));
        }
        if (parts.isEmpty()) {
            return rows.stream().allMatch(row -> row.get(change.name()) == null)
                    ? change.label() + " 无法计算：对比期没有数据。"
                    : "";
        }
        return change.label() + " " + String.join("，", parts) + "。";
    }

    /** 数值最高或最低的一行，没有数值的行不参与。 */
    private static Optional<Map<String, Object>> end(
            List<Map<String, Object>> rows, OutputColumn metric, boolean lowest) {
        Comparator<Map<String, Object>> byValue =
                Comparator.comparingDouble(row -> ((Number) row.get(metric.name())).doubleValue());
        // 并列时取排在前面的一行。
        return rows.stream()
                .filter(row -> row.get(metric.name()) instanceof Number)
                .min(lowest ? byValue : byValue.reversed());
    }

    /** 多维结果的行数是组合数，各维度分别去重，峰值保留整组坐标。 */
    private static String grouped(
            QueryResult result,
            List<OutputColumn> dimensions,
            OutputColumn metric,
            List<Map<String, Object>> rows,
            boolean lowest) {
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
                        + (rows.size() > result.rows().size()
                                ? "（预览前 " + result.rows().size() + " 条）"
                                : "");
        var peak = end(rows, metric, lowest);
        if (peak.isEmpty()) {
            return summary + "。";
        }
        var best = peak.get();
        var location = new java.util.StringJoiner("、");
        for (var dim : dimensions) {
            location.add(
                    dim.label() + " " + java.util.Objects.toString(best.get(dim.name()), "未分类"));
        }
        return summary
                + "。"
                + metric.label()
                + (lowest ? "最低的是「" : "最高的是「")
                + location
                + "」（"
                + value(best.get(metric.name()), metric)
                + "）。";
    }

    private static String value(Object v, OutputColumn c) {
        if (v instanceof Number n && "compare".equals(c.role())) {
            return c.name().endsWith("_diff")
                    ? Fmt.diff(n.doubleValue(), c.format())
                    : Fmt.change(n.doubleValue());
        }
        return v instanceof Number n
                ? Fmt.number(n.doubleValue(), c.format() == null ? "number" : c.format())
                : "—";
    }
}
