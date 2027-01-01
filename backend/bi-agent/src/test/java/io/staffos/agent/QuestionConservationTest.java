package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.SemanticQuery.Options;
import io.staffos.query.protocol.SemanticQuery.OrderBy;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.SemanticModel;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** 条件守恒：模型返回的查询每次只少一个条件，最终都不能被采纳。替身模型不联网。 */
class QuestionConservationTest {
    private static final AgentFixture F = new AgentFixture();
    private static final Scope SAM = DemoModel.steward("sam");
    private static final SemanticModel MODEL = F.semantics.current(SAM);
    private static final JsonMapper JSON = new JsonMapper();
    private static final Path QUESTIONS =
            Path.of("../bi-app/src/test/resources/eval/questions.yaml");

    /** 规则已读懂整句时，逐项对照规则的理解，漏掉条件的模型查询一律退回规则结果。 */
    @Test
    void neverAdoptsAModelQueryThatLostACondition() throws Exception {
        JsonNode root = YAMLMapper.builder().build().readTree(Files.readString(QUESTIONS));
        var checked = new TreeMap<String, Integer>();
        var adopted = new ArrayList<String>();
        for (JsonNode item : root.get("questions")) {
            if (item.has("after") || item.has("as") || item.has("limit") || item.has("model")) {
                continue;
            }
            String text = item.get("q").asString();
            if (!(F.rules.parse(text, MODEL, SAM) instanceof ParseOutcome.Understood ruled)) {
                continue;
            }
            drops(ruled.query())
                    .forEach((name, dropped) -> {
                        checked.merge(name.replaceAll("#.*", ""), 1, Integer::sum);
                        if (!(answer(text, dropped) instanceof ParseOutcome.Understood got)
                                || !got.query().equals(ruled.query())) {
                            adopted.add(name + "：" + text);
                        }
                    });
        }
        assertThat(adopted).isEmpty();
        // 题集变小或条件不再生成时，零遗漏没有意义。
        for (var kind : List.of("对比", "筛选", "公式", "分组", "门槛", "条数", "指标", "排名", "时间")) {
            assertThat(checked.getOrDefault(kind, 0)).as(kind).isGreaterThan(10);
        }
    }

    /** 规则认不出指标、由模型补全时，先确认完整答案会被采纳，再确认少任何条件都不采纳。 */
    @ParameterizedTest
    @CsvSource({
        "上周华东卖了多少钱,上周华东GMV",
        "上周各渠道退了多少钱,上周各渠道退款金额",
        "上周华东各渠道卖了多少钱前3名,上周华东各渠道GMV前3名",
        "上周退货情况同比,上周退款金额同比",
    })
    void completionKeepsEveryStatedCondition(String text, String plain) {
        assertThat(F.rules.parse(text, MODEL, SAM)).isInstanceOf(ParseOutcome.Clarify.class);
        var full = ((ParseOutcome.Understood) F.rules.parse(plain, MODEL, SAM)).query();
        assertThat(answer(text, full))
                .isInstanceOfSatisfying(
                        ParseOutcome.Understood.class,
                        got -> assertThat(got.query()).isEqualTo(full));
        assertThat(drops(full))
                .hasSizeGreaterThan(1)
                .allSatisfy((name, dropped) ->
                        assertThat(answer(text, dropped))
                                .as(name)
                                .isInstanceOf(ParseOutcome.Clarify.class));
    }

    private static ParseOutcome answer(String text, SemanticQuery reply) {
        String body = JSON.writeValueAsString(reply);
        return new LlmQuestionParser((system, user) -> body, F.queries, F.rules)
                .parse(text, MODEL, SAM);
    }

    /** 每个结果只比原查询少一个条件，键为条件类别和序号。 */
    private static Map<String, SemanticQuery> drops(SemanticQuery q) {
        var out = new LinkedHashMap<String, SemanticQuery>();
        if (!q.derived().isEmpty()) {
            out.put("公式", q.edit().derived(List.of()).build());
        } else if (q.metrics().size() > 1) {
            for (int i = 0; i < q.metrics().size(); i++) {
                out.put("指标#" + i, q.edit().metrics(without(q.metrics(), i)).build());
            }
        }
        for (int i = 0; i < q.dimensions().size(); i++) {
            out.put("分组#" + i, q.edit().dimensions(without(q.dimensions(), i)).build());
        }
        var filters = q.filters();
        if (filters != null && filters.and() != null) {
            for (int i = 0; i < filters.and().size(); i++) {
                var rest = without(filters.and(), i);
                var tree = rest.size() == 1 ? rest.getFirst() : FilterNode.and(rest);
                out.put("筛选#" + i, q.edit().filters(tree).build());
            }
        } else if (filters != null) {
            out.put("筛选", q.edit().filters(null).build());
        }
        if (q.having() != null) {
            out.put("门槛", q.edit().having(null).build());
        }
        if (q.limit() != null) {
            out.put("条数", q.edit().limit(null).build());
            // 没有条数时的排序只是默认展示顺序，不是用户说出的条件。
            out.put("排名", q.edit().orderBy(List.of()).build());
        }
        var time = q.time();
        if (time != null) {
            out.put("时间", q.edit().time(null).build());
            if (!time.compare().isEmpty()) {
                out.put(
                        "对比",
                        q.withTime(
                                new TimeSpec(
                                        time.field(),
                                        time.grain(),
                                        time.range(),
                                        List.of(),
                                        time.timezone(),
                                        time.calendar(),
                                        time.days())));
            }
        }
        additionalDrops(q, out);
        return out;
    }

    private static <T> List<T> without(List<T> list, int index) {
        var next = new ArrayList<>(list);
        next.remove(index);
        return next;
    }

    /** 删掉时间粒度、明细和指标子集时，其他字段仍须完全相同。 */
    private static void additionalDrops(SemanticQuery query, Map<String, SemanticQuery> out) {
        TimeSpec t = query.time();
        if (t != null && t.grain() != null) {
            out.put(
                    "时间粒度",
                    query.withTime(
                            new TimeSpec(
                                    t.field(),
                                    null,
                                    t.range(),
                                    t.compare(),
                                    t.timezone(),
                                    t.calendar(),
                                    t.days())));
        }
        Options options = query.options();
        if (options != null && !"none".equals(options.rollup())) {
            out.put(
                    "汇总模式",
                    query.edit()
                            .options(
                                    new Options(
                                            "none",
                                            options.nullFill(),
                                            options.cache(),
                                            options.timeoutMs()))
                            .build());
        }
        for (int i = 0; i < query.metrics().size(); i++) {
            var ref = query.metrics().get(i);
            if (ref.projection() != null) {
                var next = new ArrayList<>(query.metrics());
                next.set(i, new MetricRef(ref.metric(), ref.caliber(), ref.alias()));
                out.put("投影#" + i, query.edit().metrics(next).build());
            }
        }
    }

    @Test
    void independentlyDropsGrainRollupAndProjection() {
        var base = ((ParseOutcome.Understood) F.rules.parse("上周GMV", MODEL, SAM)).query();
        var time = base.time();
        var daily = base.withTime(new TimeSpec(null, "day", time.range(), List.of(), null, null));
        var listing = daily.edit().options(new Options("detail", null, "prefer", null)).build();
        var ref =
                new MetricRef(
                        "gmv", null, null, new SemanticQuery.Projection("subset", "channel", "直播"));
        var subset = base.edit().metrics(List.of(ref)).build();
        assertThat(drops(daily)).containsEntry("时间粒度", base);
        assertThat(drops(listing))
                .containsEntry("汇总模式", daily.edit().options(Options.DEFAULTS).build());
        assertThat(drops(subset)).containsEntry("投影#0", base);
        assertThat(QuestionFrame.fromQuery(base, List.of()).replays(daily)).isFalse();
        assertThat(QuestionFrame.fromQuery(daily, List.of()).replays(listing)).isFalse();
        assertThat(QuestionFrame.fromQuery(base, List.of()).replays(subset)).isFalse();
    }

    /** 字段目录来自协议本身。增加字段后必须为它提供反例或说明豁免原因。 */
    @Test
    void allProtocolFieldsAreAccountedFor() {
        covered(
                SemanticQuery.class,
                Map.of(
                        "metrics",
                        "指标",
                        "derived",
                        "公式",
                        "dimensions",
                        "分组",
                        "filters",
                        "筛选",
                        "having",
                        "门槛",
                        "time",
                        "时间",
                        "orderBy",
                        "排名",
                        "limit",
                        "条数",
                        "options",
                        "汇总模式"),
                Map.of("version", "协议版本由解析器必填校验", "dataset", "限定目录由授权和数据集范围校验"));
        covered(
                TimeSpec.class,
                Map.of("grain", "时间粒度", "compare", "对比", "range", "时间"),
                Map.of(
                        "field",
                        "追问帧不支持改日期字段，无法还原时停止",
                        "timezone",
                        "按租户解释，模型不能覆盖",
                        "calendar",
                        "模型不能指定财年配置",
                        "days",
                        "节假日归属由租户日历核验"));
        covered(
                MetricRef.class,
                Map.of("metric", "指标", "projection", "投影"),
                Map.of("alias", "别名只用于显示", "caliber", "追问帧不支持改口径，无法还原时停止"));
        covered(
                Options.class,
                Map.of("rollup", "汇总模式"),
                Map.of("nullFill", "模型不能自行填空", "cache", "缓存策略由服务端决定", "timeoutMs", "超时上限由服务端决定"));
    }

    private static void covered(
            Class<? extends Record> type,
            Map<String, String> checks,
            Map<String, String> exemptions) {
        assertThat(exemptions.values()).allSatisfy(reason -> assertThat(reason).isNotBlank());
        assertThat(removalKinds()).containsAll(checks.values());
        var fields = new ArrayList<>(checks.keySet());
        fields.addAll(exemptions.keySet());
        assertThat(Arrays.stream(type.getRecordComponents()).map(RecordComponent::getName).toList())
                .as("%s 有字段未登记删除方式或豁免原因", type.getSimpleName())
                .containsExactlyInAnyOrderElementsOf(fields);
    }

    /** 这里只确认每种变异确实会执行。各自能否查询由上面的正反例独立验证。 */
    private static List<String> removalKinds() {
        var ref =
                new MetricRef(
                        "gmv", null, null, new SemanticQuery.Projection("subset", "channel", "直播"));
        var query =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(ref, MetricRef.of("order_cnt")),
                        List.of(),
                        List.of(SemanticQuery.DimensionRef.of("province")),
                        FilterNode.leaf("area", "eq", "华东"),
                        FilterNode.leaf("order_cnt", "gt", 1),
                        new TimeSpec(
                                null,
                                "day",
                                TimeSpec.TimeRange.relative("last_week", null),
                                List.of("wow"),
                                null,
                                null),
                        List.of(new OrderBy("order_cnt", true)),
                        2,
                        new Options("total", null, "prefer", null));
        var actions = drops(query);
        actions.putAll(
                drops(
                        query.edit()
                                .derived(
                                        List.of(
                                                new SemanticQuery.Derived(
                                                        "order_cnt_delta", "delta(order_cnt)")))
                                .build()));
        return actions.keySet().stream().map(name -> name.replaceAll("#.*", "")).toList();
    }

    /** 次级排序或派生表达式即使可以编译，无法无损还原也不能采用。 */
    @Test
    void modelCannotSmuggleSecondaryOrderingOrAnUnrepresentableExpression() {
        String plain = "上周华东各渠道GMV前3名";
        String incomplete = "上周华东各渠道卖了多少钱前3名";
        var base = ((ParseOutcome.Understood) F.rules.parse(plain, MODEL, SAM)).query();
        assertThat(answer(incomplete, base))
                .isInstanceOfSatisfying(
                        ParseOutcome.Understood.class,
                        accepted -> assertThat(accepted.source()).isEqualTo("model"));
        var secondary =
                base.edit()
                        .orderBy(List.of(base.orderBy().getFirst(), new OrderBy("channel", false)))
                        .build();
        var calculation =
                base.edit()
                        .derived(
                                List.of(
                                        new SemanticQuery.Derived(
                                                "relative_to_avg", "vs_average(gmv)")))
                        .build();
        for (var candidate : List.of(secondary, calculation)) {
            F.queries.compile(candidate, MODEL, SAM);
            assertThat(answer(incomplete, candidate))
                    .as(candidate.toString())
                    .isInstanceOf(ParseOutcome.Clarify.class);
            assertThat(answer(plain, candidate))
                    .isInstanceOfSatisfying(
                            ParseOutcome.Understood.class,
                            fallback -> assertThat(fallback.query()).isEqualTo(base));
        }
    }
}
