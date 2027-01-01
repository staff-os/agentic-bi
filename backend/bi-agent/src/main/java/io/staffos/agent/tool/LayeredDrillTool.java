package io.staffos.agent.tool;

import io.staffos.query.QueryRows;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import io.staffos.review.Evidence;
import io.staffos.review.Shape;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.skill.BuiltinTools;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** 在贡献最大的取值内继续拆解，最多三层。每层先看该取值自身的变化是否显著，再在候选维度中取最集中的一项；下一层没有明显集中时停止。只用于可加指标，比率的差值不能逐层相加。 */
public final class LayeredDrillTool implements AnalysisTool {
    static final int MAX_LAYERS = 3;

    /** 某个取值占上一层变化的比例达到一半才算集中，否则继续拆解没有意义。 */
    static final double CONCENTRATED = 0.5;

    private final SemanticRepository semantics;
    private final QueryService queries;
    private final double threshold;

    public LayeredDrillTool(SemanticRepository semantics, QueryService queries, double threshold) {
        this.semantics = semantics;
        this.queries = queries;
        this.threshold = threshold;
    }

    @Override
    public String name() {
        return BuiltinTools.LAYERED_DRILLDOWN;
    }

    /**
     * 一层的结果。
     *
     * @param share 占上一层变化的比例
     * @param column 维度列名
     * @param siblings 这一层的完整拆解，供审查核对
     */
    private record Layer(
            String dimension,
            String label,
            String value,
            double current,
            double previous,
            double delta,
            double share,
            String column,
            Evidence siblings) {}

    @Override
    public ToolOutput run(ToolCall call) {
        List<Layer> path = new ArrayList<>();
        Set<String> pool = new LinkedHashSet<>();
        Evidence base = null;
        for (ToolOutput out : call.upstream().values()) {
            if (!(out.data().get("dimension") instanceof String dimension)) {
                continue;
            }
            pool.add(dimension);
            Layer first = first(out, dimension);
            if (first != null && (path.isEmpty() || first.share() > path.getFirst().share())) {
                path.clear();
                path.add(first);
                base = out.evidence();
            }
        }
        if (path.isEmpty() || base == null) {
            return new ToolOutput("没有可以继续拆解的取值", null, Map.of(), false);
        }
        SemanticModel model = semantics.current(call.scope());
        Set<String> skipped = new LinkedHashSet<>();
        String why = "已拆到第 " + MAX_LAYERS + " 层";
        while (path.size() < MAX_LAYERS) {
            Layer last = path.getLast();
            if (!significant(last)) {
                why = "「" + last.value() + "」自身变化不显著";
                break;
            }
            Layer next = next(call, model, path, pool, skipped);
            if (next == null) {
                why =
                        "下一层没有明显集中的取值"
                                + (skipped.isEmpty()
                                        ? ""
                                        : "（" + String.join("、", skipped) + "取值过多，没有判断）");
                break;
            }
            path.add(next);
        }
        return output(call, path, base, why);
    }

    private boolean significant(Layer l) {
        return l.previous() == 0
                ? l.current() != 0
                : Math.abs(l.delta() / l.previous()) >= threshold;
    }

    private static @Nullable Layer first(ToolOutput out, String dimension) {
        Evidence e = out.evidence();
        if (e == null
                || Boolean.TRUE.equals(out.data().get("masked"))
                || !(out.data().get("topContribution") instanceof Double share)
                || share <= 0) {
            return null;
        }
        Map<String, Object> top = e.rows().getFirst();
        Object value = out.data().get("top");
        return usable(value)
                ? new Layer(
                        dimension,
                        String.valueOf(out.data().get("dimensionLabel")),
                        String.valueOf(value),
                        (double) top.get("current"),
                        (double) top.get("previous"),
                        (double) top.get("delta"),
                        share,
                        String.valueOf(out.data().get("column")),
                        e)
                : null;
    }

    /** 空值无法作为筛选条件再次查询。 */
    private static boolean usable(@Nullable Object value) {
        return value != null && !"null".equals(value) && !String.valueOf(value).isBlank();
    }

    private @Nullable Layer next(
            ToolCall call,
            SemanticModel model,
            List<Layer> path,
            Set<String> pool,
            Set<String> skipped) {
        skipped.clear();
        Layer best = null;
        for (String dimension : candidates(model, path, pool)) {
            Layer found = split(call, path, dimension, skipped);
            if (found != null && (best == null || found.share() > best.share())) {
                best = found;
            }
        }
        return best;
    }

    /** 已定位维度的下级，以及计划中其余维度。已定位维度的上级只有一个取值，不能说明问题。 */
    private static List<String> candidates(
            SemanticModel model, List<Layer> path, Set<String> pool) {
        Set<String> used = new LinkedHashSet<>();
        for (Layer l : path) {
            String key = l.dimension();
            while (key != null && used.add(key)) {
                key = model.dimension(key).map(Dimension::parent).orElse(null);
            }
        }
        Set<String> out = new LinkedHashSet<>();
        for (Dimension d : model.dimensions()) {
            if (d.parent() != null && used.contains(d.parent())) {
                out.add(d.key());
            }
        }
        out.addAll(pool);
        out.removeAll(used);
        return List.copyOf(out);
    }

    /** 在已定位的范围内按一个维度拆解。取值没有读全时不判断，并把维度名称记入 {@code skipped}。 */
    private @Nullable Layer split(
            ToolCall call, List<Layer> path, String dimension, Set<String> skipped) {
        String metric = call.required("metric");
        String compare = call.param("compare", "wow");
        List<FilterNode> filters = new ArrayList<>();
        FilterNode asked = call.filters();
        if (asked != null) {
            filters.add(asked);
        }
        path.forEach(l -> filters.add(FilterNode.leaf(l.dimension(), "eq", l.value())));
        SemanticQuery q =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(MetricRef.of(metric)),
                        List.of(),
                        List.of(DimensionRef.of(dimension)),
                        FilterNode.and(filters),
                        null,
                        new TimeSpec(null, null, call.range(), List.of(compare), null, null),
                        List.of(),
                        DrilldownTool.MAX_VALUES,
                        null);
        try {
            queries.compile(q, call.scope());
        } catch (io.staffos.common.BiException e) {
            // 指标不支持这个维度，换下一个。取数失败不在此列，会使本步骤失败。
            return null;
        }
        QueryRows page = queries.page(q, call.scope());
        QueryResult r = page.result();
        if (!page.complete()) {
            skipped.add(r.columns().getFirst().label());
            return null;
        }
        if (page.rows().size() < 2 || !r.lineage().maskedFields().isEmpty()) {
            return null;
        }
        String column = r.columns().getFirst().name();
        Evidence siblings =
                new Evidence(
                        call.nodeId() + "/" + (path.size() + 1),
                        "「" + path.getLast().value() + "」按" + r.columns().getFirst().label() + "拆解",
                        List.of(column, "current", "previous", "delta"),
                        page.rows().stream()
                                .map(row -> cells(row, column, metric, compare))
                                .toList(),
                        false,
                        r.lineage().queryFingerprint(),
                        Fmt.period(r.lineage().resolvedTime()));
        Layer top = null;
        double total = path.getLast().delta();
        for (Map<String, Object> row : page.rows()) {
            double current = MetricChangeTool.num(row.get(metric));
            double previous = MetricChangeTool.num(row.get(metric + "_" + compare + "_prev"));
            double delta = current - previous;
            double share = total == 0 ? 0 : delta / total;
            if (share >= CONCENTRATED
                    && usable(row.get(column))
                    && (top == null || share > top.share())) {
                top =
                        new Layer(
                                dimension,
                                r.columns().getFirst().label(),
                                String.valueOf(row.get(column)),
                                current,
                                previous,
                                delta,
                                share,
                                column,
                                siblings);
            }
        }
        return top;
    }

    private static Map<String, Object> cells(
            Map<String, Object> row, String column, String metric, String compare) {
        double current = MetricChangeTool.num(row.get(metric));
        double previous = MetricChangeTool.num(row.get(metric + "_" + compare + "_prev"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(column, String.valueOf(row.get(column)));
        out.put("current", current);
        out.put("previous", previous);
        out.put("delta", current - previous);
        return out;
    }

    private static ToolOutput output(ToolCall call, List<Layer> path, Evidence base, String why) {
        if (path.size() < 2) {
            return new ToolOutput("没有继续拆解：" + why, null, Map.of(), false);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> steps = new ArrayList<>();
        List<Shape.Layer> shape = new ArrayList<>();
        List<Evidence> supporting = new ArrayList<>();
        double overall = 1;
        for (int i = 0; i < path.size(); i++) {
            Layer l = path.get(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("layer", String.valueOf(i + 1));
            row.put("dimension", l.label());
            row.put("value", l.value());
            row.put("current", l.current());
            row.put("previous", l.previous());
            row.put("delta", l.delta());
            row.put("contribution", l.share());
            overall *= l.share();
            row.put("overall", overall);
            shape.add(new Shape.Layer(l.dimension(), l.siblings().id(), l.column()));
            if (i > 0) {
                supporting.add(l.siblings());
            }
            rows.add(row);
            steps.add(
                    String.format(
                            "%s「%s」占%s变化的 %.1f%%",
                            l.label(), l.value(), i == 0 ? "全部" : "上一层", l.share() * 100));
        }
        Evidence evidence =
                new Evidence(
                        call.nodeId(),
                        "逐层定位",
                        List.of(
                                "layer",
                                "dimension",
                                "value",
                                "current",
                                "previous",
                                "delta",
                                "contribution",
                                "overall"),
                        rows,
                        false,
                        base.source(),
                        base.period());
        return new ToolOutput(
                "逐层定位："
                        + String.join("，", steps)
                        + String.format("，最终占全部变化的 %.1f%%；", overall * 100)
                        + why,
                evidence,
                Map.of(
                        "layers",
                        path.stream().map(Layer::value).toList(),
                        "located",
                        path.stream().collect(Collectors.toMap(Layer::dimension, Layer::value)),
                        "overall",
                        overall,
                        ToolOutput.SHAPE,
                        new Shape.Path(call.nodeId(), call.required("metric"), shape),
                        ToolOutput.SUPPORTING,
                        supporting),
                false);
    }
}
