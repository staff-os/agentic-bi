package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QueryRequirements;
import io.staffos.agent.nlq.SpokenQuery;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.FilterNode;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CatalogRequestTest {
    private static final Scope USER = DemoModel.steward("reader");
    private static final AgentFixture F = new AgentFixture();
    private static final SemanticModel MODEL =
            F.semantics.update(b -> {
                BusinessMeasuresTest.add(b, "check_count", "领料记录数", "条", "dt", AggFunction.COUNT);
                BusinessMeasuresTest.add(
                        b, "stock", "涂料用量", "公斤", "visit_user_cnt", AggFunction.SUM);
                BusinessMeasuresTest.add(b, "used", "溶剂用量", "公斤", "pay_user_cnt", AggFunction.SUM);
                BusinessMeasuresTest.add(
                        b, "charge", "包装成本", "元", "refund_amount", AggFunction.SUM);
                BusinessMeasuresTest.add(
                        b, "partners", "独立渠道数", "个", "channel", AggFunction.COUNT_DISTINCT);
                return b;
            });

    private static ParseOutcome.Understood read(String message) {
        return SpokenQuery.read(
                message, MODEL, MODEL.dataset("ds_trade").orElseThrow(), USER, F.queries);
    }

    @Test
    void filtersRawValuesBeforeSummingADifferentMeasure() {
        for (var condition : List.of("支付金额为空", "支付金额不为空", "支付金额为0", "单笔支付金额超过20元", "单笔支付金额至少20元")) {
            String text = "昨天" + condition + "的包装成本合计";
            var answer = read(text);
            assertThat(answer).as(condition).isNotNull();
            var q = answer.query();
            assertThat(q.metrics()).extracting(m -> m.metric()).containsExactly("charge");
            assertThat(q.filters().field()).isEqualTo("pay_amount");
            assertThat(q.having()).isNull();
            assertThat(QueryRequirements.problem(text, q, MODEL)).as(condition).isNull();
            F.queries.execute(q, USER);
        }
        assertThat(read("上周支付金额为空的包装成本合计").query().filters())
                .isEqualTo(FilterNode.leaf("pay_amount", "is_null", true));
        assertThat(read("上周支付金额不为空的包装成本合计").query().filters())
                .isEqualTo(FilterNode.leaf("pay_amount", "is_null", false));
        assertThat(QueryRequirements.problem("昨天支付金额为空的包装成本合计", read("昨天包装成本合计").query(), MODEL))
                .isNotNull();
        assertThat(read("昨天单笔支付金额至少20公斤的包装成本合计")).isNull();
        assertThat(read("昨天单笔不存在字段超过1元的包装成本合计")).isNull();
    }

    @Test
    void keepsCompoundUnitsAndMemberScopedZeroSeparate() {
        var text = "上周各渠道的涂料用量，合计超过125千克的有哪些";
        var result = F.rules.parse(text, MODEL, USER);
        assertThat(result).isInstanceOf(ParseOutcome.Understood.class);
        var q = ((ParseOutcome.Understood) result).query();
        assertThat(q.having().value().toString()).isEqualTo("125");
        var scoped = read("上月搜索中支付金额是零的包装成本合计").query();
        assertThat(scoped.filters().and()).hasSize(2);
        assertThat(scoped.filters().leaves())
                .extracting(FilterNode::field)
                .containsExactlyInAnyOrder("channel", "pay_amount");
        assertThat(scoped.metrics()).hasSize(1);
        assertThat(QueryRequirements.problem("上月搜索中支付金额是零的包装成本合计", scoped, MODEL)).isNull();
        assertThat(
                        QueryRequirements.problem(
                                "上月搜索中支付金额是零的包装成本合计", read("上月搜索的包装成本合计").query(), MODEL))
                .isNotNull();
    }

    @Test
    void allocatesOnlyWithAnApprovedObjectKey() {
        for (var text : List.of("上周包装成本合计除以独立渠道数", "上周每个独立渠道平摊多少包装成本")) {
            var answer = read(text);
            assertThat(answer).isNotNull();
            assertThat(answer.query().derived().getFirst().expr())
                    .isEqualTo("ratio(charge, partners)");
            assertThat(QueryRequirements.problem(text, answer.query(), MODEL)).isNull();
            F.queries.execute(answer.query(), USER);
        }
        var wrong = read("上周包装成本合计除以去重后的客户数");
        assertThat(wrong).isNull();
    }

    @Test
    void bindExplicitOperandsBeforeShowingASecondColumnOrDividing() {
        var both = read("昨天各渠道的涂料用量与包装成本分别列出");
        var direct = read("昨天每个渠道涂料用量和包装成本对照");
        assertThat(direct.query()).isEqualTo(both.query());
        assertThat(both).isNotNull();
        assertThat(both.query().metrics()).extracting("metric").containsExactly("stock", "charge");
        assertThat(both.query().dimensions()).extracting("dimension").containsExactly("channel");
        assertThat(read("昨天涂料用量和包装成本三列都要")).isNull();
        var share = read("上周各大区的溶剂比率，用溶剂用量除以涂料用量");
        assertThat(share).isNotNull();
        assertThat(share.query().derived().getFirst().expr()).isEqualTo("ratio(used, stock)");
        assertThat(read("昨天各渠道的溶剂比率，用包装成本除以溶剂用量")).isNull();
        var avg = read("上周每条平均承担多少包装成本，用包装成本合计除以领料记录数");
        assertThat(avg).isNotNull();
        assertThat(avg.query().derived().getFirst().expr()).isEqualTo("ratio(charge, check_count)");
        assertThat(read("上周每条平均承担多少包装成本，用涂料用量合计除以领料记录数")).isNull();
    }

    @Test
    void adjacentMembersKeepTheTwoExplicitPairs() {
        var answer = read("上月只看华东直播以及华南搜索，包装成本总和");
        assertThat(answer).isNotNull();
        var left =
                FilterNode.and(
                        List.of(
                                FilterNode.leaf("area", "eq", "华东"),
                                FilterNode.leaf("channel", "eq", "直播")));
        var right =
                FilterNode.and(
                        List.of(
                                FilterNode.leaf("area", "eq", "华南"),
                                FilterNode.leaf("channel", "eq", "搜索")));
        assertThat(answer.query().filters()).isEqualTo(FilterNode.or(List.of(left, right)));
        F.queries.execute(answer.query(), USER);
        var other = read("上月华东的搜索或华南的直播这两个组合的包装成本合计");
        assertThat(other).isNotNull();
        assertThat(other.query().filters()).isNotEqualTo(answer.query().filters());
    }

    @Test
    void checksNegativeConditionsAndNamesAgainstTheSameData() {
        var both = read("昨天排除直播并且剔除华东后的包装成本合计");
        assertThat(both).isNotNull();
        assertThat(both.query().filters().and())
                .containsExactly(
                        FilterNode.leaf("channel", "ne", "直播"),
                        FilterNode.leaf("area", "ne", "华东"));
        F.queries.execute(both.query(), USER);
        var row =
                new io.staffos.query.protocol.SemanticQuery(
                        "semq/v1",
                        "ds_trade",
                        List.of(
                                io.staffos.query.protocol.SemanticQuery.MetricRef.of(
                                        "check_count")),
                        List.of(),
                        List.of(),
                        FilterNode.leaf("channel", "eq", "直播"),
                        null,
                        null,
                        List.of(),
                        null,
                        null);
        assertThat(QueryRequirements.problem("昨天领料记录中直播的有多少条", row, MODEL)).isNull();
        assertThat(QueryRequirements.problem("昨天中直播的有多少条", row, MODEL)).isNotNull();
        var same = read("上周不含华东且排除华南的涂料用量合计");
        assertThat(same.query().filters())
                .isEqualTo(FilterNode.leaf("area", "not_in", List.of("华东", "华南")));
        var other = read("昨天排除华东，只看其余大区的溶剂用量");
        assertThat(other.query().filters()).isEqualTo(FilterNode.leaf("area", "ne", "华东"));
        var counted = read("上月华南有多少条来自直播");
        assertThat(counted.query().filters().and())
                .containsExactly(
                        FilterNode.leaf("area", "eq", "华南"),
                        FilterNode.leaf("channel", "eq", "直播"));
    }

    @Test
    void classifierNeverSelectsOneOfTwoProductsOrChangesDeclaredUnits() {
        var result = read("昨天直播总共使用了多少公斤涂料");
        assertThat(result.query().metrics().getFirst().metric()).isEqualTo("stock");
        assertThat(result.query().filters()).isEqualTo(FilterNode.leaf("channel", "eq", "直播"));
        var another = read("昨天直播共耗用了多少公斤溶剂");
        assertThat(another.query().metrics().getFirst().metric()).isEqualTo("used");
    }

    @Test
    void operationsKeepTheTypedOutputAndOperandOrder() {
        var subtraction = read("上周总涂料用量减去总溶剂用量，差多少公斤");
        assertThat(subtraction.query().derived().getFirst().expr()).isEqualTo("stock - used");
        F.queries.execute(subtraction.query(), USER);
        var addition = read("昨天总和定义为溶剂用量加上涂料用量，计算");
        assertThat(addition.query().derived().getFirst().expr()).isEqualTo("used + stock");
        var grouped = read("上周按大区和渠道统计涂料用量");
        assertThat(grouped.query().dimensions())
                .extracting("dimension")
                .containsExactly("area", "channel");
        var paired = read("昨天只合计华东的直播和华南的搜索两组包装成本");
        assertThat(paired.query().filters().or()).hasSize(2);
        assertThat(paired.query().filters().or()).allMatch(pair -> pair.and().size() == 2);
        assertThat(QueryRequirements.problem("只合计华东的直播和华南的搜索两组包装成本", paired.query(), MODEL))
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "昨天排除直播并且剔除不存在的渠道后的包装成本合计",
                "昨天只合计华东的直播和华南的搜索三组包装成本",
                "昨天华东总共使用了多少毫升溶剂",
                "上周总涂料用量减总溶剂用量，差多少吨",
                "上月总金额定义为溶剂用量加上涂料用量，计算",
                "昨天直播总共使用了多少公斤未知材料",
                "上月按大区和未声明的字段统计涂料用量",
                "上周按大区和渠道统计涂料用量再除以未知基数"
            })
    void rejectsUnverifiedQualifiers(String message) {
        assertThat(read(message)).isNull();
    }
}
