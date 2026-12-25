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
import io.staffos.review.Shape;
import io.staffos.skill.BuiltinTools;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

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
        boolean empty = row.get(metric) == null;
        double current = num(row.get(metric));
        double previous = num(row.get(metric + "_" + compare + "_prev"));
        String column = metric + "_" + compare;
        double change =
                points
                        ? num(row.get(column + "_diff"))
                        // 对比期为负数时，除以对比期会把增减方向写反。
                        : rate(current, previous);
        // 本期没有数据时不能按 0 计算，否则会写成下降 100%。
        Baseline.Gap gap =
                empty
                        ? new Baseline.Gap("没有数据", false)
                        : Baseline.gap(queries, q, metric, compare, r, call.scope());
        boolean significant =
                gap == null && Math.abs(change) >= (points ? pointThreshold : ratioThreshold);
        String label = mcol.label();
        String changeText = points ? Fmt.points(change) : Fmt.change(change);
        ResolvedTime time = r.lineage().resolvedTime();
        String summary =
                gap == null
                        ? compared(
                                range,
                                time,
                                compare,
                                label + "为 " + Fmt.number(current, format),
                                Fmt.number(previous, format),
                                changeText + (significant ? "" : "（变化不显著）"))
                        : unknown(
                                period(range, time, compare) + label,
                                empty ? null : Fmt.number(current, format),
                                gap);
        Map<String, Object> evidenceRow = new LinkedHashMap<>();
        evidenceRow.put("metric", metric);
        evidenceRow.put("current", empty ? null : current);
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
        data.put("current", current);
        data.put("empty", empty);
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
        if (gap == null) {
            data.put(ToolOutput.SHAPE, new Shape.Total(call.nodeId(), metric, points));
        }
        boolean halt = !significant && Boolean.parseBoolean(call.param("halt_if_flat", "false"));
        return new ToolOutput(summary, evidence, data, halt);
    }

    /** 滚动周期没有约定俗成的起止日，写明实际统计的日期。具体日期的名称已经写明本期。 */
    private static String period(TimeRange range, @Nullable ResolvedTime time, String compare) {
        boolean rolling = range.n() != null && time != null && time.compare().get(compare) != null;
        return Fmt.range(range) + (rolling ? dates(time.start(), time.end()) : "");
    }

    private static String compared(
            TimeRange range,
            @Nullable ResolvedTime time,
            String compare,
            String current,
            String previous,
            String change) {
        ResolvedTime.Period base = time == null ? null : time.compare().get(compare);
        boolean stated = base != null && (range.n() != null || range.start() != null);
        return period(range, time, compare)
                + current
                + "，对比期"
                + (stated ? dates(base.start(), base.end()) : "")
                + " "
                + previous
                + "，"
                + Fmt.compare(compare)
                + " "
                + change;
    }

    /** 缺少本期或对比期时只陈述有的那部分。 */
    private static String unknown(String of, @Nullable String current, Baseline.Gap gap) {
        return of + (current == null ? "没有数据" : "为 " + current + "，" + gap.text()) + "，无法判断变化";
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
