package io.staffos.agent.tool;

import io.staffos.common.BiException;
import io.staffos.query.QueryService;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.result.Lineage;
import io.staffos.query.result.QueryResult;
import io.staffos.review.Evidence;
import io.staffos.semantic.model.MetricExpression;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.skill.BuiltinTools;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 按口径拆开一个指标，比较每一项的变化，并算出只变动该项时指标会变多少。这是算术关系，不说明业务原因。取不到构成时报告照常生成。 */
public final class MetricPartsTool implements AnalysisTool {
    /** 同方向影响中占到这个比例，才说变化主要来自某一项。 */
    private static final double DOMINANT = 0.6;

    private final SemanticRepository semantics;
    private final QueryService queries;

    public MetricPartsTool(SemanticRepository semantics, QueryService queries) {
        this.semantics = semantics;
        this.queries = queries;
    }

    @Override
    public String name() {
        return BuiltinTools.METRIC_PARTS;
    }

    @Override
    public ToolOutput run(ToolCall call) {
        try {
            return compare(call);
        } catch (BiException e) {
            return none("暂时无法比较指标构成，其他步骤不受影响");
        }
    }

    private static ToolOutput none(String why) {
        return new ToolOutput(why, null, Map.of(), false);
    }

    /** 一项的变化。{@code change} 对百分比是差值，其余是比例，对比期为 0 时没有比例。 */
    private record Part(
            String key,
            String name,
            String format,
            double current,
            double previous,
            @Nullable Double change,
            @Nullable Double effect) {}

    private ToolOutput compare(ToolCall call) {
        String metric = call.required("metric");
        String compare = call.param("compare", "wow");
        var model = semantics.current(call.scope());
        MetricParts parts = MetricParts.of(model, metric, call.scope()).orElse(null);
        if (parts == null) {
            return none("该指标没有可以拆开的构成");
        }
        QueryResult r =
                queries.execute(
                        parts.query(call.range(), compare, call.filters()),
                        parts.model(),
                        call.scope());
        Map<String, Object> row = r.rows().isEmpty() ? Map.of() : r.rows().getFirst();
        Map<String, Double> current = new LinkedHashMap<>();
        Map<String, Double> previous = new LinkedHashMap<>();
        for (MetricParts.Item item : parts.items()) {
            if (!(row.get(item.key()) instanceof Number cur)
                    || !(row.get(item.key() + "_" + compare + "_prev") instanceof Number prev)) {
                return none("本期或对比期缺少数据，无法比较指标构成");
            }
            current.put(item.key(), cur.doubleValue());
            previous.put(item.key(), prev.doubleValue());
        }
        double before = MetricExpression.evaluate(parts.expression(), previous);
        double delta = MetricExpression.evaluate(parts.expression(), current) - before;
        List<Part> found = new ArrayList<>();
        for (MetricParts.Item item : parts.items()) {
            Map<String, Double> only = new LinkedHashMap<>(previous);
            double cur = current.getOrDefault(item.key(), 0d);
            double prev = previous.getOrDefault(item.key(), 0d);
            only.put(item.key(), cur);
            double effect = MetricExpression.evaluate(parts.expression(), only) - before;
            String format = format(r, item.key());
            boolean percent = "percent".equals(format);
            Double change =
                    percent
                            ? (Double) (cur - prev)
                            : prev == 0 ? null : (cur - prev) / Math.abs(prev);
            found.add(
                    new Part(
                            item.key(),
                            item.name(),
                            format,
                            cur,
                            prev,
                            change,
                            Double.isFinite(effect) ? effect : null));
        }
        return output(call, model.metric(metric).orElseThrow(), parts, found, delta, r);
    }

    private static ToolOutput output(
            ToolCall call,
            io.staffos.semantic.model.Metric metric,
            MetricParts parts,
            List<Part> found,
            double delta,
            QueryResult r) {
        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (Part p : found) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("part", p.name());
            e.put("current", p.current());
            e.put("previous", p.previous());
            Double diff = p.change();
            if (diff != null) {
                e.put("change", diff);
            }
            if (p.effect() != null) {
                e.put("effect", p.effect());
            }
            rows.add(e);
            String change =
                    diff == null
                            ? "对比期为 0"
                            : "percent".equals(p.format()) ? Fmt.points(diff) : Fmt.change(diff);
            texts.add(p.name() + " " + Fmt.number(p.current(), p.format()) + "（" + change + "）");
        }
        List<String> drivers = drivers(found, delta);
        String summary = metric.name() + "的构成：" + String.join("，", texts);
        if (drivers.size() == 1) {
            summary += "。按算式拆开看，变化主要来自「" + drivers.getFirst() + "」";
        } else if (!drivers.isEmpty()) {
            summary += "。按算式拆开看，「" + String.join("」「", drivers) + "」都有影响";
        }
        Evidence evidence =
                new Evidence(
                        call.nodeId(),
                        metric.name() + "的构成变化",
                        List.of("part", "current", "previous", "change", "effect"),
                        rows,
                        false,
                        r.lineage().queryFingerprint(),
                        Fmt.period(r.lineage().resolvedTime()));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("parts", rows);
        data.put("drivers", drivers);
        data.put("lineage", lineage(r.lineage(), parts));
        data.put("sql", r.sql());
        data.put("freshness", r.freshness());
        return new ToolOutput(summary, evidence, data, false);
    }

    /** 与指标变化方向相同的各项，按影响从大到小。最大的一项占比足够高时只返回它。有一项算不出影响就不排序，避免漏掉真正的来源。 */
    private static List<String> drivers(List<Part> parts, double delta) {
        if (!Double.isFinite(delta)
                || delta == 0
                || parts.stream().anyMatch(p -> p.effect() == null)) {
            return List.of();
        }
        List<Part> same =
                parts.stream()
                        .filter(p -> effect(p) * delta > 0)
                        .sorted(
                                Comparator.comparingDouble((Part p) -> Math.abs(effect(p)))
                                        .reversed())
                        .toList();
        double sum = same.stream().mapToDouble(p -> Math.abs(effect(p))).sum();
        if (!same.isEmpty() && Math.abs(effect(same.getFirst())) >= DOMINANT * sum) {
            return List.of(same.getFirst().name());
        }
        return same.stream().map(Part::name).toList();
    }

    private static double effect(Part p) {
        Double e = p.effect();
        return e == null ? 0 : e;
    }

    private static String format(QueryResult r, String column) {
        return r.columns().stream()
                .filter(c -> c.name().equals(column))
                .map(OutputColumn::format)
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElse("number");
    }

    /** 比率的分子和分母没有自己的口径，来源统一写原指标的口径，不出现临时编号。 */
    private static Lineage lineage(Lineage l, MetricParts parts) {
        if (parts.caliber().isComposite()) {
            return l;
        }
        String id = parts.caliber().id();
        return new Lineage(
                l.queryFingerprint(),
                l.sqlHash(),
                List.of(id),
                l.datasets(),
                l.resolvedTime(),
                l.dataAsOf(),
                l.aclFingerprint(),
                l.modelVersion(),
                l.unverified(),
                l.metrics().stream()
                        .map(m ->
                                new Lineage.MetricTrace(
                                        m.key(),
                                        m.name(),
                                        id,
                                        parts.caliber().version(),
                                        m.source(),
                                        m.role(),
                                        m.dataset(),
                                        m.datasetName(),
                                        m.table(),
                                        m.summary(),
                                        m.formula(),
                                        m.timeField(),
                                        m.additivity(),
                                        m.approver(),
                                        m.inputs()))
                        .toList(),
                l.fields(),
                l.rowFilters(),
                l.maskedFields(),
                l.sqlParams());
    }
}
