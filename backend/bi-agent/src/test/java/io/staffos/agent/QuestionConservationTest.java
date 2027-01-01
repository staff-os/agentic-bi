package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.SemanticModel;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** 条件守恒：模型返回的查询每次只少一个条件，或多一个用户没说的限制，最终都不能被采纳。替身模型不联网。 */
class QuestionConservationTest {
    private static final AgentFixture F = new AgentFixture(null, AgentFixture.holidays(2025, 2026));
    private static final RuleBasedQuestionParser RULES = new RuleBasedQuestionParser(F.queries);
    private static final Scope SAM = DemoModel.steward("sam");
    private static final SemanticModel MODEL = F.semantics.current(SAM);
    private static final JsonMapper JSON = new JsonMapper();
    private static final Path QUESTIONS =
            Path.of("../bi-app/src/test/resources/eval/questions.yaml");

    /** 查询的组成部分与删除方式的对应关系，值为 {@link #drops} 使用的类别。 */
    private static final Map<String, String> DROPPED =
            Map.ofEntries(
                    Map.entry("SemanticQuery.metrics", "指标"),
                    Map.entry("SemanticQuery.derived", "公式"),
                    Map.entry("SemanticQuery.dimensions", "分组"),
                    Map.entry("SemanticQuery.filters", "筛选"),
                    Map.entry("SemanticQuery.having", "门槛"),
                    Map.entry("SemanticQuery.time", "时间"),
                    Map.entry("SemanticQuery.orderBy", "排名"),
                    Map.entry("SemanticQuery.limit", "条数"),
                    Map.entry("FilterNode.or", "或者"),
                    Map.entry("TimeSpec.grain", "时间粒度"),
                    Map.entry("TimeSpec.range", "时间范围"),
                    Map.entry("TimeSpec.compare", "对比"),
                    Map.entry("TimeSpec.days", "日期类型"));

    /** 规则在这条路径上不会写入、模型也不能自行加上的组成部分，值为 {@link #inventions} 使用的类别。 */
    private static final Map<String, String> INVENTED =
            Map.of("MetricRef.projection", "指标限定", "Options.rollup", "明细");

    /** 固定题集没有覆盖的条件。 */
    private static final List<String> MORE =
            List.of(
                    "上周工作日各渠道GMV",
                    "上月非工作日GMV",
                    "上周华东或者直播的GMV",
                    "上月华南或者搜索的订单数",
                    "哪些渠道GMV连续3周下降",
                    "订单数连续2个月上升的大区");

    /** 不单独删除的组成部分及原因。 */
    private static final Map<String, String> EXEMPT =
            Map.ofEntries(
                    Map.entry("SemanticQuery.version", "协议版本"),
                    Map.entry("SemanticQuery.dataset", "由绑定推导"),
                    Map.entry("SemanticQuery.options", "按 Options 的各项登记"),
                    Map.entry("MetricRef.metric", "随指标整体删除"),
                    Map.entry("MetricRef.caliber", "规则不写入，取当前口径"),
                    Map.entry("MetricRef.alias", "显示名称"),
                    Map.entry("Projection.operation", "随指标限定整体删除"),
                    Map.entry("Projection.field", "随指标限定整体删除"),
                    Map.entry("Projection.value", "随指标限定整体删除"),
                    Map.entry("Derived.name", "随公式整体删除"),
                    Map.entry("Derived.expr", "随公式整体删除"),
                    Map.entry("DimensionRef.dimension", "随分组整体删除"),
                    Map.entry("DimensionRef.level", "规则不写入，直接使用下级维度"),
                    Map.entry("DimensionRef.alias", "显示名称"),
                    Map.entry("FilterNode.and", "逐个删除叶子"),
                    Map.entry("FilterNode.field", "随叶子整体删除"),
                    Map.entry("FilterNode.op", "随叶子整体删除"),
                    Map.entry("FilterNode.value", "随叶子整体删除"),
                    Map.entry("OrderBy.field", "随排名整体删除"),
                    Map.entry("OrderBy.desc", "随排名整体删除"),
                    Map.entry("Options.nullFill", "展示方式"),
                    Map.entry("Options.cache", "执行参数"),
                    Map.entry("Options.timeoutMs", "执行参数"),
                    Map.entry("TimeSpec.field", "规则不写入，取口径的时间字段"),
                    Map.entry("TimeSpec.timezone", "规则不写入，取租户设置"),
                    Map.entry("TimeSpec.calendar", "规则不写入，取租户设置"),
                    Map.entry("TimeRange.relative", "随时间范围整体删除"),
                    Map.entry("TimeRange.n", "随时间范围整体删除"),
                    Map.entry("TimeRange.start", "随时间范围整体删除"),
                    Map.entry("TimeRange.end", "随时间范围整体删除"),
                    Map.entry("TimeRange.lastYear", "由节假日推算"),
                    Map.entry("Span.start", "由节假日推算"),
                    Map.entry("Span.end", "由节假日推算"));

    /** 查询结构新增字段时在这里失败，必须补上删除方式或写明豁免原因。 */
    @Test
    void everyPartOfAQueryIsDroppedOrExempt() {
        var registered = new ArrayList<>(DROPPED.keySet());
        registered.addAll(INVENTED.keySet());
        registered.addAll(EXEMPT.keySet());
        assertThat(parts(SemanticQuery.class, new TreeSet<>()))
                .as("新字段须登记到 DROPPED 或 INVENTED 并补上对应用例，或登记到 EXEMPT 并写明原因")
                .containsExactlyInAnyOrderElementsOf(registered);
    }

    /** 列出 record 及其引用的各层 record 的全部组件。 */
    private static TreeSet<String> parts(Class<?> type, TreeSet<String> out) {
        for (var part : type.getRecordComponents()) {
            if (out.add(type.getSimpleName() + "." + part.getName())) {
                records(part.getGenericType()).forEach(next -> parts(next, out));
            }
        }
        return out;
    }

    private static Stream<Class<?>> records(Type type) {
        if (type instanceof ParameterizedType generic) {
            return Stream.of(generic.getActualTypeArguments())
                    .flatMap(QuestionConservationTest::records);
        }
        return type instanceof Class<?> c && c.isRecord() ? Stream.of(c) : Stream.empty();
    }

    /** 规则已读懂整句时，逐项对照规则的理解，漏掉条件的模型查询一律退回规则结果。 */
    @Test
    void neverAdoptsAModelQueryThatLostACondition() throws Exception {
        JsonNode root = YAMLMapper.builder().build().readTree(Files.readString(QUESTIONS));
        var texts = new ArrayList<>(MORE);
        for (JsonNode item : root.get("questions")) {
            if (!item.has("after") && !item.has("as") && !item.has("limit") && !item.has("model")) {
                texts.add(item.get("q").asString());
            }
        }
        var checked = new TreeMap<String, Integer>();
        var adopted = new ArrayList<String>();
        var unread = new ArrayList<>(MORE);
        for (String text : texts) {
            // 已验证问句直接返回，不询问模型，计入会虚增覆盖。
            if (!(RULES.parse(text, MODEL, SAM) instanceof ParseOutcome.Understood ruled)
                    || ruled.source().startsWith("verified:")) {
                continue;
            }
            unread.remove(text);
            assertThat(written(ruled.query())).as(text).isEmpty();
            drops(ruled.query())
                    .forEach((name, dropped) -> {
                        checked.merge(name.replaceAll("#.*", ""), 1, Integer::sum);
                        if (!(answer(text, dropped) instanceof ParseOutcome.Understood got)
                                || !got.query().equals(ruled.query())) {
                            adopted.add(name + "：" + text);
                        }
                    });
        }
        assertThat(unread).isEmpty();
        assertThat(adopted).isEmpty();
        // 题集变小或条件不再生成时，零遗漏没有意义。
        assertThat(checked)
                .containsOnlyKeys(DROPPED.values())
                .allSatisfy((name, count) ->
                        assertThat(count)
                                .as(name)
                                .isGreaterThan(List.of("或者", "日期类型").contains(name) ? 1 : 10));
    }

    /** 豁免原因是「规则不写入」的组成部分必须始终为空，否则须改为逐项删除。 */
    private static List<String> written(SemanticQuery q) {
        var out = new ArrayList<String>();
        for (var ref : q.metrics()) {
            if (ref.caliber() != null || ref.projection() != null) {
                out.add("指标 " + ref);
            }
        }
        for (var ref : q.dimensions()) {
            if (ref.level() != null) {
                out.add("分组 " + ref);
            }
        }
        var time = q.time();
        if (time != null
                && (time.field() != null || time.timezone() != null || time.calendar() != null)) {
            out.add("时间 " + time);
        }
        if (q.options() != null) {
            out.add("选项 " + q.options());
        }
        return out;
    }

    /** 用户没有说过的限制会改变数字，而理解说明里看不出来。 */
    @ParameterizedTest
    @ValueSource(strings = {"上周GMV", "上周各渠道GMV", "上周工作日各渠道GMV", "上周华东各渠道GMV"})
    void neverAdoptsARestrictionTheUserDidNotState(String text) {
        var plain = ((ParseOutcome.Understood) RULES.parse(text, MODEL, SAM)).query();
        // 先确认原样返回会被采纳，全部拒绝不算通过。
        assertThat(answer(text, plain))
                .isInstanceOfSatisfying(
                        ParseOutcome.Understood.class,
                        got -> assertThat(got.source()).isEqualTo("model"));
        assertThat(inventions(plain))
                .containsKeys(INVENTED.values().toArray(String[]::new))
                .allSatisfy((name, changed) ->
                        assertThat(answer(text, changed))
                                .as(name)
                                .isInstanceOfSatisfying(
                                        ParseOutcome.Understood.class,
                                        got -> assertThat(got.query()).isEqualTo(plain)));
    }

    private static Map<String, SemanticQuery> inventions(SemanticQuery q) {
        var subset =
                new SemanticQuery.MetricRef(
                        q.metrics().getFirst().metric(),
                        null,
                        null,
                        new SemanticQuery.Projection("subset", "channel", "直播"));
        return Map.of(
                "指标限定", new Parts(q).metrics(List.of(subset)).build(),
                "明细",
                        new Parts(q)
                                .options(new SemanticQuery.Options("detail", null, "prefer", null))
                                .build(),
                "条数", new Parts(q).limit(2).build(),
                "公式",
                        new Parts(q)
                                .derived(List.of(new SemanticQuery.Derived("doubled", "gmv * 2")))
                                .build());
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
        assertThat(RULES.parse(text, MODEL, SAM)).isInstanceOf(ParseOutcome.Clarify.class);
        var full = ((ParseOutcome.Understood) RULES.parse(plain, MODEL, SAM)).query();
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
        return new LlmQuestionParser((system, user) -> body, F.queries, RULES)
                .parse(text, MODEL, SAM);
    }

    /** 每个结果只比原查询少一个条件，键为条件类别和序号。 */
    private static Map<String, SemanticQuery> drops(SemanticQuery q) {
        var out = new LinkedHashMap<String, SemanticQuery>();
        if (!q.derived().isEmpty()) {
            out.put("公式", new Parts(q).derived(List.of()).build());
        } else if (q.metrics().size() > 1) {
            for (int i = 0; i < q.metrics().size(); i++) {
                out.put("指标#" + i, new Parts(q).metrics(without(q.metrics(), i)).build());
            }
        }
        for (int i = 0; i < q.dimensions().size(); i++) {
            out.put("分组#" + i, new Parts(q).dimensions(without(q.dimensions(), i)).build());
        }
        withoutLeaves(
                q.filters(), (i, rest) -> out.put("筛选#" + i, new Parts(q).filters(rest).build()));
        withoutLeaves(
                q.having(), (i, rest) -> out.put("门槛#" + i, new Parts(q).having(rest).build()));
        if (q.filters() != null && q.filters().or() != null) {
            out.put("或者", new Parts(q).filters(FilterNode.and(q.filters().or())).build());
        }
        if (q.limit() != null) {
            out.put("条数", new Parts(q).limit(null).build());
            // 没有条数时的排序只是默认展示顺序，不是用户说出的条件。
            out.put("排名", new Parts(q).order(List.of()).build());
        }
        var time = q.time();
        if (time != null) {
            out.put("时间", new Parts(q).time(null).build());
            var grain = time.grain();
            var range = time.range();
            var compare = time.compare();
            var days = time.days();
            if (grain != null) {
                out.put("时间粒度", q.withTime(time(time, null, range, compare, days)));
            }
            if (range != null) {
                out.put("时间范围", q.withTime(time(time, grain, null, compare, days)));
            }
            if (!compare.isEmpty()) {
                out.put("对比", q.withTime(time(time, grain, range, List.of(), days)));
            }
            if (days != null) {
                out.put("日期类型", q.withTime(time(time, grain, range, compare, null)));
            }
        }
        return out;
    }

    private static TimeSpec time(
            TimeSpec from,
            @Nullable String grain,
            TimeSpec.@Nullable TimeRange range,
            List<String> compare,
            @Nullable String days) {
        return new TimeSpec(
                from.field(), grain, range, compare, from.timezone(), from.calendar(), days);
    }

    /** 逐个删掉条件树的叶子，只剩一个子条件时去掉外层。 */
    private static void withoutLeaves(
            @Nullable FilterNode tree, BiConsumer<Integer, @Nullable FilterNode> use) {
        if (tree == null) {
            return;
        }
        for (int i = 0; i < tree.leaves().size(); i++) {
            use.accept(i, prune(tree, new int[] {i}));
        }
    }

    private static @Nullable FilterNode prune(FilterNode node, int[] skip) {
        if (node.isLeaf()) {
            return skip[0]-- == 0 ? null : node;
        }
        var all = node.and();
        var rest = new ArrayList<FilterNode>();
        for (FilterNode child : all != null ? all : node.or()) {
            FilterNode kept = prune(child, skip);
            if (kept != null) {
                rest.add(kept);
            }
        }
        if (rest.size() < 2) {
            return rest.isEmpty() ? null : rest.getFirst();
        }
        return all != null ? FilterNode.and(rest) : FilterNode.or(rest);
    }

    private static <T> List<T> without(List<T> list, int index) {
        var next = new ArrayList<>(list);
        next.remove(index);
        return next;
    }

    /** 逐项替换查询的一部分，其余保持不变。 */
    private static final class Parts {
        private final SemanticQuery q;
        private List<SemanticQuery.MetricRef> metrics;
        private List<SemanticQuery.Derived> derived;
        private List<SemanticQuery.DimensionRef> dimensions;
        private FilterNode filters;
        private FilterNode having;
        private TimeSpec time;
        private List<SemanticQuery.OrderBy> order;
        private Integer limit;
        private SemanticQuery.Options options;

        Parts(SemanticQuery q) {
            this.q = q;
            metrics = q.metrics();
            derived = q.derived();
            dimensions = q.dimensions();
            filters = q.filters();
            having = q.having();
            time = q.time();
            order = q.orderBy();
            limit = q.limit();
            options = q.options();
        }

        Parts metrics(List<SemanticQuery.MetricRef> next) {
            metrics = next;
            return this;
        }

        Parts derived(List<SemanticQuery.Derived> next) {
            derived = next;
            return this;
        }

        Parts dimensions(List<SemanticQuery.DimensionRef> next) {
            dimensions = next;
            return this;
        }

        Parts filters(FilterNode next) {
            filters = next;
            return this;
        }

        Parts having(FilterNode next) {
            having = next;
            return this;
        }

        Parts time(TimeSpec next) {
            time = next;
            return this;
        }

        Parts order(List<SemanticQuery.OrderBy> next) {
            order = next;
            return this;
        }

        Parts limit(Integer next) {
            limit = next;
            return this;
        }

        Parts options(SemanticQuery.@Nullable Options next) {
            options = next;
            return this;
        }

        SemanticQuery build() {
            return new SemanticQuery(
                    q.version(),
                    q.dataset(),
                    metrics,
                    derived,
                    dimensions,
                    filters,
                    having,
                    time,
                    order,
                    limit,
                    options);
        }
    }
}
