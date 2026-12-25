package io.staffos.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.review.ReviewResult.Credibility;
import io.staffos.review.ReviewResult.Verdict;
import io.staffos.review.Structure.Check;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** 归因逻辑的核对。每个用例从一份正确的报告出发，只改坏一处。 */
class StructureReviewTest {
    private final ReviewAgent agent = new ReviewAgent();

    /** 一份正确的归因：总数从 1000 降到 900，华东降 90，其中江苏降 80。 */
    private static final class Draft {
        final List<Map<String, Object>> total = new ArrayList<>();
        final List<Map<String, Object>> areas = new ArrayList<>();
        final List<Map<String, Object>> channels = new ArrayList<>();
        final List<Map<String, Object>> provinces = new ArrayList<>();
        final List<Map<String, Object>> layers = new ArrayList<>();
        final List<Map<String, Object>> events = new ArrayList<>();
        final List<Shape> shapes = new ArrayList<>();
        final List<Claim> claims = new ArrayList<>();
        final List<Cause> causes = new ArrayList<>();
        final List<Evidence> supporting = new ArrayList<>();
        Map<String, List<String>> fixed = Map.of();

        Draft() {
            total.add(map("metric", "gmv", "current", 900d, "previous", 1000d, "change", -0.1));
            areas.add(part("area", "华东", 410, 500, 0.9));
            areas.add(part("area", "华南", 490, 500, 0.1));
            channels.add(part("channel", "直播", 340, 400, 0.6));
            channels.add(part("channel", "搜索", 560, 600, 0.4));
            provinces.add(part("province", "江苏", 220, 300, 80 / 90d));
            provinces.add(part("province", "上海", 190, 200, 10 / 90d));
            layers.add(layer("1", "华东", 410, 500, 0.9, 0.9));
            layers.add(layer("2", "江苏", 220, 300, 80 / 90d, 0.8));
            events.add(
                    event(
                            "ev1",
                            "incident",
                            Map.of("area", List.of("华东"), "province", List.of("江苏"))));
            shapes.add(new Shape.Total("confirm", "gmv", false));
            shapes.add(new Shape.Breakdown("drill:area", "gmv", "area", "area", true, 2, false));
            shapes.add(
                    new Shape.Breakdown(
                            "drill:channel", "gmv", "channel", "channel", true, 2, false));
            shapes.add(
                    new Shape.Path(
                            "path",
                            "gmv",
                            List.of(
                                    new Shape.Layer("area", "drill:area", "area"),
                                    new Shape.Layer("province", "path/2", "province"))));
            claims.add(top("drill:area", "area", "华东", -90));
            claims.add(top("drill:channel", "channel", "直播", -60));
            claims.add(fact(new Figure("合计", 0.8, "path", Map.of("layer", "2"), "overall")));
            claims.add(new Claim("主要原因：停电", Claim.Kind.INFERENCE, List.of(), List.of("events")));
            causes.add(new Cause(3, "gmv", "events", "ev1"));
        }

        ReviewInput input() {
            List<String> parts = List.of("current", "previous", "delta", "contribution");
            supporting.add(table("path/2", "province", parts, provinces));
            List<Evidence> evidence = new ArrayList<>();
            evidence.add(
                    table("confirm", "metric", List.of("current", "previous", "change"), total));
            evidence.add(table("drill:area", "area", columns(parts, areas), areas));
            evidence.add(table("drill:channel", "channel", columns(parts, channels), channels));
            if (!layers.isEmpty()) {
                evidence.add(
                        table(
                                "path",
                                "layer",
                                List.of("value", "contribution", "overall"),
                                layers));
            }
            evidence.add(table("events", "id", List.of("name", "scope"), events));
            return new ReviewInput(
                    new AnalysisReport("t", "c", claims, evidence),
                    null,
                    fixed,
                    shapes,
                    supporting,
                    causes);
        }

        private static List<String> columns(List<String> all, List<Map<String, Object>> rows) {
            return all.stream().filter(c -> rows.getFirst().containsKey(c)).toList();
        }

        void replace(int shape, Shape with) {
            shapes.set(shape, with);
        }
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            out.put((String) pairs[i], pairs[i + 1]);
        }
        return out;
    }

    private static Map<String, Object> part(
            String column, Object value, double current, double previous, double share) {
        return map(
                column,
                value,
                "current",
                current,
                "previous",
                previous,
                "delta",
                current - previous,
                "contribution",
                share);
    }

    private static Map<String, Object> layer(
            String n, String value, double current, double previous, double share, double overall) {
        Map<String, Object> row = part("value", value, current, previous, share);
        row.put("layer", n);
        row.put("overall", overall);
        return row;
    }

    private static Map<String, Object> event(String id, String type, Map<String, ?> scope) {
        return map("id", id, "type", type, "name", "停电", "scope", scope);
    }

    private static Evidence table(
            String id, String key, List<String> columns, List<Map<String, Object>> rows) {
        List<String> all = new ArrayList<>(List.of(key));
        all.addAll(columns);
        return new Evidence(id, "表 " + id, all, rows, false, "fp");
    }

    private static Claim fact(Figure... figures) {
        return new Claim("结论", Claim.Kind.FACT, List.of(figures), List.of());
    }

    private static Claim top(String evidence, String column, String value, double delta) {
        return fact(new Figure("变化量", delta, evidence, Map.of(column, value), "delta"));
    }

    private ReviewResult review(Consumer<Draft> change) {
        Draft d = new Draft();
        change.accept(d);
        return agent.review(d.input());
    }

    /** 只由指定的检查项发现问题。 */
    private void finds(Check check, Verdict verdict, String text, Consumer<Draft> change) {
        Draft d = new Draft();
        change.accept(d);
        ReviewInput input = d.input();
        assertThat(agent.structure(input).findings())
                .as(text)
                .isNotEmpty()
                .allSatisfy(f -> assertThat(f.check()).isEqualTo(check))
                .anySatisfy(f -> assertThat(f.issue().problem()).contains(text));
        assertThat(agent.review(input).verdict()).isEqualTo(verdict);
    }

    private void passes(Consumer<Draft> change) {
        ReviewResult r = review(change);
        assertThat(r.issues()).isEmpty();
        assertThat(r.verdict()).isEqualTo(Verdict.PASS);
    }

    /** 去掉逐层定位和主要原因，只看拆解。 */
    private static void onlyBreakdowns(Draft d) {
        d.shapes.removeIf(Shape.Path.class::isInstance);
        d.layers.clear();
        d.claims.remove(3);
        d.claims.remove(2);
        d.causes.clear();
    }

    @Test
    void aSoundAttributionPasses() {
        ReviewResult r = review(d -> {});
        assertThat(r.issues()).isEmpty();
        assertThat(r.verdict()).isEqualTo(Verdict.PASS);
        assertThat(r.credibility()).isEqualTo(Credibility.HIGH);
    }

    @Test
    void sharesWithoutADeclaredBreakdownAreNotTrusted() {
        finds(
                Check.DECLARED,
                Verdict.INSUFFICIENT_EVIDENCE,
                "没有说明拆解方式",
                d -> {
                    onlyBreakdowns(d);
                    d.shapes.remove(2);
                });
        finds(
                Check.DECLARED,
                Verdict.INSUFFICIENT_EVIDENCE,
                "缺少证据",
                d -> {
                    onlyBreakdowns(d);
                    d.shapes.add(new Shape.Breakdown("gone", "gmv", "x", "x", true, 1, false));
                });
    }

    // ---- 合计闭合

    /** 漏读取值时，贡献度按读到的行仍合计为 100%，只有与总变化比较才能发现。 */
    @Test
    void missingValuesDoNotAddUpToTheTotal() {
        Consumer<Draft> partial =
                d -> {
                    onlyBreakdowns(d);
                    d.channels.clear();
                    d.channels.add(part("channel", "直播", 340, 400, 1));
                    d.replace(
                            2,
                            new Shape.Breakdown(
                                    "drill:channel", "gmv", "channel", "channel", true, 1, false));
                };
        Draft d = new Draft();
        partial.accept(d);
        assertThat(agent.structure(d.input()).findings())
                .extracting(Structure.Finding::check)
                .containsExactly(Check.CLOSURE, Check.CONTRIBUTION);
        assertThat(review(partial).verdict()).isEqualTo(Verdict.FAIL);
    }

    @Test
    void overlappingValuesDoNotAddUpToTheTotal() {
        finds(
                Check.CLOSURE,
                Verdict.FAIL,
                "有重叠或多算",
                d -> {
                    onlyBreakdowns(d);
                    d.channels.add(part("channel", "线下", 50, 50, 0));
                    d.replace(
                            2,
                            new Shape.Breakdown(
                                    "drill:channel", "gmv", "channel", "channel", true, 3, false));
                });
    }

    /** 总量只差 0.2%，在数值容差内，但占到变化量的 2%。 */
    @Test
    void aSmallGapInTheTotalCanBeALargePartOfTheChange() {
        finds(
                Check.CLOSURE,
                Verdict.FAIL,
                "变化合计",
                d -> {
                    onlyBreakdowns(d);
                    d.channels.set(1, part("channel", "搜索", 562, 600, 0.38));
                });
        // 差 0.4，是变化量的 0.4%，在容差内。
        passes(d -> {
            onlyBreakdowns(d);
            d.channels.set(1, part("channel", "搜索", 560.4, 600, 0.396));
        });
    }

    // ---- 覆盖与互斥

    @Test
    void valuesMustBeListedOnceAndCompletely() {
        finds(
                Check.COVERAGE,
                Verdict.INSUFFICIENT_EVIDENCE,
                "共 34 个取值，只列出 2 个",
                d -> {
                    onlyBreakdowns(d);
                    d.replace(
                            2,
                            new Shape.Breakdown(
                                    "drill:channel", "gmv", "channel", "channel", true, 34, false));
                });
        finds(
                Check.COVERAGE,
                Verdict.FAIL,
                "出现多次",
                d -> {
                    onlyBreakdowns(d);
                    d.channels.set(1, part("channel", "搜索", 280, 300, 0.2));
                    d.channels.add(part("channel", "搜索", 280, 300, 0.2));
                    d.replace(
                            2,
                            new Shape.Breakdown(
                                    "drill:channel", "gmv", "channel", "channel", true, 3, false));
                });
        finds(
                Check.COVERAGE,
                Verdict.INSUFFICIENT_EVIDENCE,
                "已脱敏",
                d -> {
                    onlyBreakdowns(d);
                    d.channels.set(1, part("channel", "搜*", 280, 300, 0.2));
                    d.channels.add(part("channel", "搜*", 280, 300, 0.2));
                    d.replace(
                            2,
                            new Shape.Breakdown(
                                    "drill:channel", "gmv", "channel", "channel", true, 3, true));
                });
    }

    // ---- 贡献度

    @Test
    void sharesAreRecalculated() {
        finds(
                Check.CONTRIBUTION,
                Verdict.FAIL,
                "按总变化计算为 0.6",
                d -> {
                    onlyBreakdowns(d);
                    d.channels.getFirst().put("contribution", 0.65);
                });
        finds(
                Check.CONTRIBUTION,
                Verdict.FAIL,
                "不等于本期减对比期",
                d -> {
                    onlyBreakdowns(d);
                    d.channels.get(1).put("delta", -41d);
                    d.channels.get(1).put("contribution", 0.41);
                    d.channels.getFirst().put("current", 341d);
                    d.channels.getFirst().put("delta", -59d);
                    d.channels.getFirst().put("contribution", 0.59);
                    d.channels.get(1).put("current", 559.5);
                    d.claims.set(1, top("drill:channel", "channel", "直播", -59));
                });
        finds(
                Check.CONTRIBUTION,
                Verdict.INSUFFICIENT_EVIDENCE,
                "缺少本期",
                d -> {
                    onlyBreakdowns(d);
                    d.shapes.removeFirst();
                    d.channels.get(1).remove("previous");
                });
    }

    @Test
    void theNamedValueMustHaveChangedTheMost() {
        finds(
                Check.CONTRIBUTION,
                Verdict.FAIL,
                "变化最大的不是「搜索」",
                d -> {
                    onlyBreakdowns(d);
                    d.claims.set(1, top("drill:channel", "channel", "搜索", -40));
                });
    }

    /** 上涨时变化最大的是增加最多的取值。各取值可以有反方向的变化。 */
    @Test
    void aRiseIsLedByTheLargestIncrease() {
        passes(d -> {
            onlyBreakdowns(d);
            d.total.set(
                    0, map("metric", "gmv", "current", 1100d, "previous", 1000d, "change", 0.1));
            d.areas.set(0, part("area", "华东", 650, 500, 1.5));
            d.areas.set(1, part("area", "华南", 450, 500, -0.5));
            d.channels.set(0, part("channel", "直播", 500, 400, 1));
            d.channels.set(1, part("channel", "搜索", 600, 600, 0));
            d.claims.set(0, top("drill:area", "area", "华东", 150));
            d.claims.set(1, top("drill:channel", "channel", "直播", 100));
        });
    }

    @Test
    void sharesOfNoChangeMeanNothing() {
        Consumer<Draft> flat =
                d -> {
                    onlyBreakdowns(d);
                    d.shapes.remove(1);
                    d.areas.forEach(r -> r.remove("contribution"));
                    d.claims.removeFirst();
                    d.total.set(
                            0,
                            map(
                                    "metric",
                                    "gmv",
                                    "current",
                                    1000d,
                                    "previous",
                                    1000d,
                                    "change",
                                    0d));
                    d.channels.set(0, part("channel", "直播", 440, 400, 1));
                    d.channels.set(1, part("channel", "搜索", 560, 600, -1));
                    d.claims.set(0, top("drill:channel", "channel", "直播", 40));
                };
        finds(Check.CONTRIBUTION, Verdict.FAIL, "贡献度", flat);
        passes(flat.andThen(d -> d.channels.forEach(r -> r.remove("contribution"))));
    }

    // ---- 不可相加的指标

    private static void rates(Draft d) {
        onlyBreakdowns(d);
        d.total.set(0, map("metric", "gmv", "current", 0.09, "previous", 0.1, "change", -0.01));
        d.replace(0, new Shape.Total("confirm", "gmv", true));
        d.areas.clear();
        d.areas.add(part("area", "华东", 0.05, 0.1, 0));
        d.areas.add(part("area", "华南", 0.12, 0.1, 0));
        d.channels.clear();
        d.channels.add(part("channel", "直播", 0.07, 0.1, 0));
        d.channels.add(part("channel", "搜索", 0.1, 0.1, 0));
        d.areas.forEach(r -> r.remove("contribution"));
        d.channels.forEach(r -> r.remove("contribution"));
        d.replace(1, new Shape.Breakdown("drill:area", "gmv", "area", "area", false, 2, false));
        d.replace(
                2,
                new Shape.Breakdown("drill:channel", "gmv", "channel", "channel", false, 2, false));
        d.claims.set(0, top("drill:area", "area", "华东", -0.05));
        d.claims.set(1, top("drill:channel", "channel", "直播", -0.03));
    }

    @Test
    void ratesHaveDifferencesButNoShares() {
        passes(StructureReviewTest::rates);
        finds(
                Check.SUMMABLE,
                Verdict.FAIL,
                "不能相加",
                d -> {
                    rates(d);
                    d.channels.forEach(r -> r.put("contribution", 0.5));
                });
        finds(
                Check.CONTRIBUTION,
                Verdict.FAIL,
                "变化最大的不是",
                d -> {
                    rates(d);
                    d.areas.add(part("area", "华北", 0.09, 0.1, 0));
                    d.areas.getLast().remove("contribution");
                    d.replace(
                            1,
                            new Shape.Breakdown(
                                    "drill:area", "gmv", "area", "area", false, 3, false));
                    d.claims.set(0, top("drill:area", "area", "华北", -0.01));
                });
    }

    @Test
    void ratesAreNotFollowedThroughLayers() {
        finds(
                Check.SUMMABLE,
                Verdict.FAIL,
                "不应逐层定位",
                d -> {
                    Shape path = d.shapes.get(3);
                    List<Map<String, Object>> layers = List.copyOf(d.layers);
                    rates(d);
                    d.layers.clear();
                    d.layers.addAll(layers);
                    d.shapes.add(path);
                });
    }

    // ---- 显著性

    @Test
    void theChangeIsRecalculated() {
        finds(
                Check.SIGNIFICANCE,
                Verdict.FAIL,
                "按本期和对比期计算为 -0.1",
                d -> {
                    onlyBreakdowns(d);
                    d.total.getFirst().put("change", -0.2);
                });
        finds(
                Check.SIGNIFICANCE,
                Verdict.INSUFFICIENT_EVIDENCE,
                "无法核对",
                d -> {
                    onlyBreakdowns(d);
                    d.total.getFirst().put("change", null);
                });
    }

    /** 总数降 2%，低于 3% 的门槛。拆解可以列出，但不能定位和写原因。 */
    private static void flat(Draft d) {
        d.total.set(0, map("metric", "gmv", "current", 4900d, "previous", 5000d, "change", -0.02));
        d.areas.set(1, part("area", "华南", 4490, 4500, 0.1));
        d.channels.set(1, part("channel", "搜索", 4560, 4600, 0.4));
    }

    @Test
    void insignificantChangesAreNotExplained() {
        passes(d -> {
            flat(d);
            onlyBreakdowns(d);
        });
        Draft d = new Draft();
        flat(d);
        assertThat(agent.structure(d.input()).findings())
                .extracting(Structure.Finding::check, f -> f.issue().claim())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(Check.SIGNIFICANCE, -1),
                        org.assertj.core.groups.Tuple.tuple(Check.SIGNIFICANCE, 3));
    }

    /** 百分点与比例用不同的门槛。 */
    @Test
    void pointsUseTheirOwnThreshold() {
        ReviewAgent strict = new ReviewAgent(new ReviewRules(0.005, 0.03, 0.02));
        Draft d = new Draft();
        rates(d);
        d.claims.add(new Claim("主要原因：停电", Claim.Kind.INFERENCE, List.of(), List.of("events")));
        d.causes.add(new Cause(2, "gmv", "events", "ev1"));
        d.events.set(0, event("ev1", "incident", Map.of("area", List.of("华东"))));
        ReviewInput input = d.input();
        assertThat(agent.structure(input).findings()).isEmpty();
        assertThat(strict.structure(input).findings())
                .extracting(Structure.Finding::check)
                .containsExactly(Check.SIGNIFICANCE);
    }

    // ---- 逐层定位

    @Test
    void everyLayerIsCheckedAgainstItsBreakdown() {
        finds(Check.LAYERS, Verdict.FAIL, "与拆解结果不一致", d -> d.layers.get(1).put("delta", -70d));
        finds(Check.LAYERS, Verdict.FAIL, "占比不正确", d -> d.layers.get(1).put("contribution", 0.8));
        finds(
                Check.LAYERS,
                Verdict.FAIL,
                "没有对应的拆解结果",
                d -> {
                    d.layers.get(1).put("value", "浙江");
                    d.causes.clear();
                });
        finds(Check.LAYERS, Verdict.FAIL, "有遗漏或重叠", d -> d.provinces.remove(1));
        finds(
                Check.LAYERS,
                Verdict.FAIL,
                "层数不正确",
                d -> {
                    d.layers.remove(1);
                    d.causes.clear();
                });
        finds(
                Check.LAYERS,
                Verdict.FAIL,
                "不是这一层变化最大的取值",
                d -> {
                    // 江苏降 50，上海降 60，浙江升 20，江苏仍超过一半。
                    d.provinces.clear();
                    d.provinces.add(part("province", "江苏", 150, 200, 50 / 90d));
                    d.provinces.add(part("province", "上海", 140, 200, 60 / 90d));
                    d.provinces.add(part("province", "浙江", 120, 100, -20 / 90d));
                    d.layers.set(1, layer("2", "江苏", 150, 200, 50 / 90d, 0.5));
                    d.claims.set(
                            2,
                            fact(new Figure("合计", 0.5, "path", Map.of("layer", "2"), "overall")));
                });
        finds(
                Check.LAYERS,
                Verdict.FAIL,
                "重复使用",
                d -> {
                    d.replace(
                            3,
                            new Shape.Path(
                                    "path",
                                    "gmv",
                                    List.of(
                                            new Shape.Layer("area", "drill:area", "area"),
                                            new Shape.Layer("area", "path/2", "province"))));
                    d.causes.clear();
                });
    }

    /** 应从变化最集中的维度开始。 */
    @Test
    void theFirstLayerIsTheMostConcentratedDimension() {
        finds(
                Check.LAYERS,
                Verdict.FAIL,
                "不是各维度中变化最集中的取值",
                d -> {
                    d.channels.set(0, part("channel", "直播", 305, 400, 0.95));
                    d.channels.set(1, part("channel", "搜索", 595, 600, 0.05));
                    d.claims.set(1, top("drill:channel", "channel", "直播", -95));
                });
        // 首位没有取值时不能再作为筛选条件，改从下一个维度开始是正确的。
        passes(d -> {
            d.channels.set(0, part("channel", "null", 305, 400, 0.95));
            d.channels.set(1, part("channel", "搜索", 595, 600, 0.05));
            d.claims.set(1, top("drill:channel", "channel", "null", -95));
        });
    }

    @Test
    void deeperLayersNeedAConcentratedAndSignificantParent() {
        finds(
                Check.LAYERS,
                Verdict.FAIL,
                "不到一半",
                d -> {
                    d.provinces.clear();
                    d.provinces.add(part("province", "江苏", 260, 300, 40 / 90d));
                    d.provinces.add(part("province", "上海", 75, 100, 25 / 90d));
                    d.provinces.add(part("province", "浙江", 75, 100, 25 / 90d));
                    d.layers.set(1, layer("2", "江苏", 260, 300, 40 / 90d, 0.4));
                    d.claims.set(
                            2,
                            fact(new Figure("合计", 0.4, "path", Map.of("layer", "2"), "overall")));
                });
        finds(
                Check.LAYERS,
                Verdict.FAIL,
                "上一层变化不显著",
                d -> {
                    // 华东自身只降 2%，总数因华南很小仍算显著。
                    d.total.set(
                            0,
                            map(
                                    "metric",
                                    "gmv",
                                    "current",
                                    4800d,
                                    "previous",
                                    5000d,
                                    "change",
                                    -0.04));
                    d.areas.set(0, part("area", "华东", 4410, 4500, 0.45));
                    d.areas.set(1, part("area", "华南", 390, 500, 0.55));
                    d.claims.set(0, top("drill:area", "area", "华南", -110));
                    d.replace(
                            1,
                            new Shape.Breakdown(
                                    "drill:area", "gmv", "area", "area", true, 2, false));
                    d.channels.set(0, part("channel", "直播", 4390, 4500, 0.55));
                    d.channels.set(1, part("channel", "搜索", 410, 500, 0.45));
                    d.claims.set(1, top("drill:channel", "channel", "直播", -110));
                    d.layers.set(0, layer("1", "直播", 4390, 4500, 0.55, 0.55));
                    d.provinces.clear();
                    d.provinces.add(part("province", "江苏", 4390, 4500, 1));
                    d.layers.set(1, layer("2", "江苏", 4390, 4500, 1, 0.55));
                    d.replace(
                            3,
                            new Shape.Path(
                                    "path",
                                    "gmv",
                                    List.of(
                                            new Shape.Layer("channel", "drill:channel", "channel"),
                                            new Shape.Layer("province", "path/2", "province"))));
                    d.claims.remove(3);
                    d.causes.clear();
                });
    }

    @Test
    void theFinalShareOfTheWholeChangeMustBeStated() {
        finds(
                Check.LAYERS,
                Verdict.INSUFFICIENT_EVIDENCE,
                "没有写明",
                d ->
                        d.claims.set(
                                2,
                                fact(
                                        new Figure(
                                                "占比",
                                                0.9,
                                                "path",
                                                Map.of("layer", "1"),
                                                "overall"))));
        finds(
                Check.LAYERS,
                Verdict.INSUFFICIENT_EVIDENCE,
                "没有写明",
                d -> {
                    d.layers.forEach(r -> r.remove("overall"));
                    d.claims.set(2, fact());
                });
        finds(
                Check.LAYERS,
                Verdict.FAIL,
                "比例不正确",
                d -> {
                    d.layers.get(1).put("overall", 0.9);
                    d.claims.set(
                            2,
                            fact(new Figure("合计", 0.9, "path", Map.of("layer", "2"), "overall")));
                });
    }

    /** 每层都过半，合起来仍可能只解释一小部分变化。 */
    @Test
    void aNarrowPathLowersCredibility() {
        ReviewResult r =
                review(d -> {
                    d.areas.set(0, part("area", "华东", 440, 500, 0.6));
                    d.areas.set(1, part("area", "华南", 460, 500, 0.4));
                    d.claims.set(0, top("drill:area", "area", "华东", -60));
                    d.provinces.set(0, part("province", "江苏", 260, 300, 40 / 60d));
                    d.provinces.set(1, part("province", "上海", 180, 200, 20 / 60d));
                    d.layers.set(0, layer("1", "华东", 440, 500, 0.6, 0.6));
                    d.layers.set(1, layer("2", "江苏", 260, 300, 40 / 60d, 0.4));
                    d.claims.set(
                            2,
                            fact(new Figure("合计", 0.4, "path", Map.of("layer", "2"), "overall")));
                });
        assertThat(r.issues()).isEmpty();
        assertThat(r.verdict()).isEqualTo(Verdict.PASS);
        assertThat(r.credibility()).isEqualTo(Credibility.MEDIUM);
    }

    // ---- 主要原因

    private static Consumer<Draft> scoped(Map<String, ?> scope) {
        return d -> d.events.set(0, event("ev1", "incident", scope));
    }

    /** 上海与江苏同属华东。只看大区会吻合，逐层定位能看出不是同一处。 */
    @Test
    void theCauseMustMatchWhereTheChangeWasFound() {
        finds(
                Check.CAUSE,
                Verdict.FAIL,
                "影响的是「上海」，变化出现在「江苏」",
                scoped(Map.of("area", List.of("华东"), "province", List.of("上海"))));
        finds(
                Check.CAUSE,
                Verdict.INSUFFICIENT_EVIDENCE,
                "没有拆解过的维度",
                scoped(Map.of("area", List.of("华东"), "category", List.of("数码"))));
        finds(Check.CAUSE, Verdict.INSUFFICIENT_EVIDENCE, "没有写明影响范围", scoped(Map.of()));
        passes(scoped(Map.of("province", List.of("上海", "江苏"))));
    }

    @Test
    void valuesTheQuestionNamedCountAsLocated() {
        Consumer<Draft> phones =
                scoped(Map.of("province", List.of("江苏"), "category", List.of("数码")));
        passes(phones.andThen(d -> d.fixed = Map.of("category", List.of("数码"))));
        finds(
                Check.CAUSE,
                Verdict.FAIL,
                "变化出现在「服装」",
                phones.andThen(d -> d.fixed = Map.of("category", List.of("服装"))));
        // 问题限定了几个取值时，以实际定位到的为准。
        finds(
                Check.CAUSE,
                Verdict.FAIL,
                "变化出现在「华东」",
                scoped(Map.of("area", List.of("华南")))
                        .andThen(d -> d.fixed = Map.of("area", List.of("华东", "华南"))));
    }

    @Test
    void onlyIncidentsExplainADropAndMustBeInTheEvidence() {
        finds(
                Check.CAUSE,
                Verdict.FAIL,
                "不能解释这个方向",
                d -> d.events.getFirst().put("type", "campaign"));
        finds(
                Check.CAUSE,
                Verdict.FAIL,
                "不在证据里",
                d -> d.causes.set(0, new Cause(3, "gmv", "events", "ev2")));
        finds(
                Check.CAUSE,
                Verdict.INSUFFICIENT_EVIDENCE,
                "缺少总变化",
                d -> d.causes.set(0, new Cause(3, "orders", "events", "ev1")));
    }

    /** 取值脱敏后无法与事件范围比较，不能当作冲突。 */
    @Test
    void maskedValuesAreNotComparedWithTheScope() {
        finds(
                Check.CAUSE,
                Verdict.INSUFFICIENT_EVIDENCE,
                "没有拆解过的维度",
                d -> {
                    scoped(Map.of("area", List.of("华东"), "channel", List.of("直播"))).accept(d);
                    d.channels.set(0, part("channel", "直*", 340, 400, 0.6));
                    d.channels.set(1, part("channel", "搜*", 560, 600, 0.4));
                    d.claims.set(1, top("drill:channel", "channel", "直*", -60));
                    d.replace(
                            2,
                            new Shape.Breakdown(
                                    "drill:channel", "gmv", "channel", "channel", true, 2, true));
                });
    }

    @Test
    void theShadowReportIsUnchanged() {
        Draft d = new Draft();
        scoped(Map.of("province", List.of("上海"))).accept(d);
        ReviewInput input = d.input();
        assertThat(agent.structure(input).findings()).hasSize(1);
        assertThat(agent.review(input.report(), input.asked()).passed()).isTrue();
    }
}
