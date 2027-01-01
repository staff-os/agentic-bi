package io.staffos.agent.tool;

import io.staffos.query.QueryRows;
import io.staffos.query.QueryService;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import io.staffos.review.Evidence;
import io.staffos.review.Shape;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.skill.BuiltinTools;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Breaks a change down by one dimension. For additive metrics each value's contribution is its
 * change divided by the total change; metrics whose groups do not add up, such as ratios, are
 * ranked by their own difference. All values are read, not the preview; with more than {@link
 * #MAX_VALUES} none is singled out.
 */
public final class DrilldownTool implements AnalysisTool {
    /** 一个维度最多读取的取值数。超过时不知道剩下的取值怎么变，不能判断谁变化最大。 */
    static final int MAX_VALUES = 200;

    private final SemanticRepository semantics;
    private final QueryService queries;

    public DrilldownTool(SemanticRepository semantics, QueryService queries) {
        this.semantics = semantics;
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
        String compare = call.param("compare", "wow");
        // 对比期缺数据时，每个取值都像是全部新增，拆解没有意义。
        if (call.upstream().values().stream()
                .map(ToolOutput::data)
                .anyMatch(d ->
                        metric.equals(d.get("metric"))
                                && Boolean.FALSE.equals(d.get("comparable")))) {
            return new ToolOutput("对比期缺少数据，不拆解变化", null, Map.of(), false);
        }
        SemanticQuery q =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(MetricRef.of(metric)),
                        List.of(),
                        List.of(DimensionRef.of(dimension)),
                        call.filters(),
                        null,
                        new TimeSpec(null, null, call.range(), List.of(compare), null, null),
                        List.of(),
                        MAX_VALUES,
                        null);
        QueryRows page = queries.page(q, call.scope());
        QueryResult r = page.result();
        String dimCol = r.columns().get(0).name();
        String dimLabel = r.columns().get(0).label();
        OutputColumn mcol =
                r.columns().stream().filter(c -> c.name().equals(metric)).findFirst().orElseThrow();
        if (!page.complete()) {
            return tooMany(dimension, dimLabel, r);
        }
        String format = mcol.format() == null ? "number" : mcol.format();
        boolean points =
                r.columns().stream()
                        .anyMatch(c -> c.name().equals(metric + "_" + compare + "_diff"));
        boolean summable = Summable.of(semantics.current(call.scope()), metric, call.scope());
        List<Map<String, Object>> rows = new ArrayList<>();
        double total = 0;
        double scale = 1;
        for (Map<String, Object> row : page.rows()) {
            double cur = MetricChangeTool.num(row.get(metric));
            double prev = MetricChangeTool.num(row.get(metric + "_" + compare + "_prev"));
            double delta =
                    points
                            ? MetricChangeTool.num(row.get(metric + "_" + compare + "_diff"))
                            : cur - prev;
            total += delta;
            scale += Math.abs(cur) + Math.abs(prev);
            Map<String, Object> e = new LinkedHashMap<>();
            e.put(dimCol, String.valueOf(row.get(dimCol)));
            e.put("current", cur);
            e.put("previous", prev);
            e.put("delta", delta);
            rows.add(e);
        }
        double sum = total;
        boolean down = total < 0;
        // 增减互相抵消时总变化只剩浮点误差，不能作为分母。
        boolean shares = summable && !points && Math.abs(sum) > 1e-9 * scale;
        if (shares) {
            rows.forEach(e -> e.put("contribution", (double) e.get("delta") / sum));
        }
        rows.sort(Comparator.comparingDouble((Map<String, Object> e) -> (double) e.get("delta")));
        if (!down) {
            java.util.Collections.reverse(rows);
        }
        List<String> columns = new ArrayList<>(List.of(dimCol, "current", "previous", "delta"));
        if (shares) {
            columns.add("contribution");
        }
        Evidence evidence =
                new Evidence(
                        call.nodeId(),
                        mcol.label() + " 按" + dimLabel + "拆解",
                        columns,
                        rows,
                        false,
                        r.lineage().queryFingerprint(),
                        Fmt.period(r.lineage().resolvedTime()));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("dimension", dimension);
        data.put("column", dimCol);
        data.put("dimensionLabel", dimLabel);
        data.put("points", points);
        boolean masked = !r.lineage().maskedFields().isEmpty();
        data.put("masked", masked);
        data.put(
                ToolOutput.SHAPE,
                new Shape.Breakdown(
                        call.nodeId(), metric, dimension, dimCol, summable, r.rowCount(), masked));
        data.put("format", format);
        data.put("lineage", r.lineage());
        data.put("sql", r.sql());
        data.put("freshness", r.freshness());
        if (rows.isEmpty()) {
            return new ToolOutput("按" + dimLabel + "拆解没有数据", evidence, data, false);
        }
        Map<String, Object> top = rows.get(0);
        data.put("top", top.get(dimCol));
        data.put("topDelta", top.get("delta"));
        data.put("topContribution", top.get("contribution"));
        String deltaText =
                "percent".equals(format)
                        ? Fmt.points((double) top.get("delta"))
                        : Fmt.number((double) top.get("delta"), format);
        String summary =
                top.get("contribution") instanceof Double c
                        ? String.format(
                                "按%s看，「%s」贡献了 %.1f%% 的变化（%s）",
                                dimLabel, top.get(dimCol), c * 100, deltaText)
                        : String.format("按%s看，「%s」变化最大（%s）", dimLabel, top.get(dimCol), deltaText);
        return new ToolOutput(summary, evidence, data, false);
    }

    /** 没有读全取值时不给出证据，避免用一部分取值判断谁变化最大。 */
    private static ToolOutput tooMany(String dimension, String label, QueryResult r) {
        return new ToolOutput(
                "按" + label + "拆解的取值超过 " + MAX_VALUES + " 个，没有判断哪个取值变化最大",
                null,
                Map.of(
                        "dimension",
                        dimension,
                        "lineage",
                        r.lineage(),
                        "sql",
                        r.sql(),
                        "freshness",
                        r.freshness()),
                false);
    }
}
