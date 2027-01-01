package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.SemanticModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
        assertThat(checked)
                .containsOnlyKeys("对比", "筛选", "公式", "分组", "门槛", "条数", "指标", "排名", "时间")
                .allSatisfy((name, count) -> assertThat(count).as(name).isGreaterThan(10));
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
            out.put("公式", new Parts(q).derived(List.of()).build());
        } else if (q.metrics().size() > 1) {
            for (int i = 0; i < q.metrics().size(); i++) {
                out.put("指标#" + i, new Parts(q).metrics(without(q.metrics(), i)).build());
            }
        }
        for (int i = 0; i < q.dimensions().size(); i++) {
            out.put("分组#" + i, new Parts(q).dimensions(without(q.dimensions(), i)).build());
        }
        var filters = q.filters();
        if (filters != null && filters.and() != null) {
            for (int i = 0; i < filters.and().size(); i++) {
                var rest = without(filters.and(), i);
                var tree = rest.size() == 1 ? rest.getFirst() : FilterNode.and(rest);
                out.put("筛选#" + i, new Parts(q).filters(tree).build());
            }
        } else if (filters != null) {
            out.put("筛选", new Parts(q).filters(null).build());
        }
        if (q.having() != null) {
            out.put("门槛", new Parts(q).having(null).build());
        }
        if (q.limit() != null) {
            out.put("条数", new Parts(q).limit(null).build());
            // 没有条数时的排序只是默认展示顺序，不是用户说出的条件。
            out.put("排名", new Parts(q).order(List.of()).build());
        }
        var time = q.time();
        if (time != null) {
            out.put("时间", new Parts(q).time(null).build());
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
        return out;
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
                    q.options());
        }
    }
}
