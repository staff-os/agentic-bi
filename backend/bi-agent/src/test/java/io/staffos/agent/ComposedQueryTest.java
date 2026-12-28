package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.nlq.SpokenQuery;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ComposedQueryTest {
    private static final AgentFixture F = new AgentFixture();
    private final Scope owner = DemoModel.steward("edits");
    private final String sid = F.agent.createSession(owner, "连续追问").id();

    private SemanticQuery seed() {
        var q =
                F.queries
                        .parser()
                        .parse(
                                """
                                {"version":"semq/v1","dataset":"ds_trade","metrics":[{"metric":"gmv","projection":{"operation":"subset","field":"channel","value":"直播"}},"gmv"],"derived":[{"name":"fraction","expr":"ratio(projected_measure, gmv)"}],"time":{"range":"last_week"}}
                                """);
        var r = F.queries.execute(q, owner);
        F.events.append(
                sid,
                EventType.ANSWER,
                Map.of("query", q, "result", r, "understood", List.of("计算：渠道占比")));
        return q;
    }

    private SessionEvent turn(String text, String expected) {
        long start = F.events.after(sid, 0).getLast().seq();
        F.agent.ask(sid, text, owner);
        var next = F.events.after(sid, start);
        assertThat(next)
                .extracting(SessionEvent::type)
                .containsExactly(
                        EventType.USER_MESSAGE, EventType.INTENT, expected, EventType.TURN_DONE);
        return next.get(2);
    }

    private SemanticQuery ask(String text) {
        return (SemanticQuery) turn(text, EventType.ANSWER).payload().get("query");
    }

    /** 失败后的省略指令不得跨过未解决修改，显式放弃后才可从原范围继续。 */
    private void discardBefore(String text) {
        turn(text, EventType.CLARIFICATION);
        turn("放弃未生效的修改", EventType.DIALOGUE);
    }

    @Test
    void ranksTheFractionAndPreservesTheProjectionAfterARejectedEdit() {
        var before = seed();
        ask("按大区分组");
        var sorted = ask("再按计算结果从高到低排");
        assertThat(sorted.orderBy()).containsExactly(new SemanticQuery.OrderBy("fraction", true));
        turn("再按成交额升序排列", EventType.CLARIFICATION);
        discardBefore("顺序反过来");
        var next = ask("顺序反过来");
        assertThat(next.orderBy()).containsExactly(new SemanticQuery.OrderBy("fraction", false));
        assertThat(next.metrics()).isEqualTo(before.metrics());
        assertThat(next.derived()).isEqualTo(before.derived());
        assertThat(ask("只保留前2名").limit()).isEqualTo(2);
    }

    @Test
    void preservesBothSidesAcrossChangesCorrectionsAndRestore() {
        var before = seed();
        var one = ask("上月，按大区分组，只看大区为华东和华南");
        assertThat(one.time().range().relative()).isEqualTo("last_month");
        assertThat(one.filters().value()).isEqualTo(List.of("华东", "华南"));
        var two = ask("再按省份分组");
        assertThat(two.dimensions()).hasSize(2);
        assertThat(two.filters()).isEqualTo(one.filters());
        turn("昨天，按未知字段分组", EventType.CLARIFICATION);
        discardBefore("去掉大区为华南");
        var four = ask("去掉大区为华南");
        assertThat(four.time()).isEqualTo(one.time());
        assertThat(four.filters().value()).isEqualTo("华东");
        turn("去掉大区为华东", EventType.CLARIFICATION);
        discardBefore("再加上大区为华北");
        var six = ask("再加上大区为华北");
        assertThat(six.filters().value()).isEqualTo(List.of("华东", "华北"));
        var seven = ask("大区改为华南");
        assertThat(seven.filters().value()).isEqualTo("华南");
        var eight = ask("取消大区筛选");
        assertThat(eight.filters()).isNull();
        var nine = ask("和去年同期比呢");
        assertThat(nine.time().compare()).containsExactly("yoy");
        assertThat(nine.metrics()).isEqualTo(before.metrics());
        assertThat(nine.derived()).isEqualTo(before.derived());
        assertThat(ask("恢复到第1轮")).isEqualTo(one);
    }

    @Test
    void commonScopeIsSeparateFromTheNumeratorAndArithmeticUsesAggregatedColumns() {
        var model = F.semantics.current(owner);
        var ds = model.dataset("ds_trade").orElseThrow();
        var ratio = SpokenQuery.read("上月大区为华东，渠道是推荐的成交额占全部成交额的比例", model, ds, owner, F.queries);
        assertThat(ratio).isNotNull();
        assertThat(ratio.query().filters().field()).isEqualTo("area");
        assertThat(ratio.query().metrics().getFirst().projection().field()).isEqualTo("channel");
        var amount = SpokenQuery.read("上月大区为华南且渠道为直播，成交额减去退款额", model, ds, owner, F.queries);
        assertThat(amount).isNotNull();
        assertThat(amount.query().filters().leaves()).hasSize(2);
        var result = F.queries.execute(amount.query(), owner);
        var row = result.rows().getFirst();
        assertThat(((Number) row.get("calculated_value")).doubleValue())
                .isCloseTo(
                        ((Number) row.get("gmv")).doubleValue()
                                - ((Number) row.get("refund_amount")).doubleValue(),
                        org.assertj.core.data.Offset.offset(0.00001));
        for (var invalid :
                List.of("上月成交额减去订单数", "上月未知值为未知，成交额加上退款额", "上月成交额乘以订单数", "上月成交额减去退款额并且再按未知项分组")) {
            assertThat(SpokenQuery.read(invalid, model, ds, owner, F.queries)).as(invalid).isNull();
        }
    }

    @Test
    void outputRequirementsMustSurviveEveryParser() {
        var model = F.semantics.current(owner);
        var parsed =
                (io.staffos.agent.nlq.ParseOutcome.Understood)
                        F.rules.parse("上月各省份成交额", model, owner, io.staffos.agent.nlq.Turn.NEW);
        for (var request : List.of("销售额有多少公斤", "成交额合计多少立方米", "销售额有几毫升", "成交额是多少小时")) {
            assertThat(OutputRequirements.check(request, parsed, model))
                    .isInstanceOf(io.staffos.agent.nlq.ParseOutcome.Clarify.class);
        }
        for (var direction : List.of("升序", "降序")) {
            var result = OutputRequirements.check("请按" + direction + "显示", parsed, model);
            assertThat(
                            ((io.staffos.agent.nlq.ParseOutcome.Understood) result)
                                    .query()
                                    .orderBy()
                                    .getFirst()
                                    .desc())
                    .isEqualTo(direction.equals("降序"));
        }
    }

    @Test
    void changesExistingGroupPeriodAndOrderOnlyOnAnExplicitMatch() {
        F.agent.ask(sid, "上月各渠道成交额", owner);
        var replaced = ask("将渠道改成省份");
        assertThat(replaced.dimensions())
                .extracting(SemanticQuery.DimensionRef::dimension)
                .containsExactly("province");
        var period = ask("统计时间调整到上周");
        assertThat(period.time().range().relative()).isEqualTo("last_week");
        var ordered = ask("再将成交额升序展示");
        assertThat(ordered.orderBy().getFirst().desc()).isFalse();
        var result = ask("只保留前2名");
        assertThat(result.limit()).isEqualTo(2);
        assertThat(result.orderBy()).isEqualTo(ordered.orderBy());
        turn("将省份换成未知分组", EventType.CLARIFICATION);
    }

    @Test
    void groupedAlternativesStayIntactAcrossUndoAndIndependentResets() {
        var base = seed();
        var selected = ask("限定大区为华东或省份为福建");
        assertThat(selected.filters().or()).hasSize(2);
        assertThat(selected.metrics()).isEqualTo(base.metrics());
        turn("删除大区条件", EventType.CLARIFICATION);
        discardBefore("按省份分组");
        var grouped = ask("按省份分组");
        assertThat(grouped.filters()).isEqualTo(selected.filters());
        assertThat(ask("撤销上次修改")).isEqualTo(selected);
        var both = ask("上月，按渠道分组");
        assertThat(both.filters()).isEqualTo(selected.filters());
        var plain = ask("取消分组");
        assertThat(plain.dimensions()).isEmpty();
        assertThat(plain.filters()).isEqualTo(selected.filters());
        assertThat(plain.metrics()).isEqualTo(base.metrics());
        assertThat(ask("同比").time().compare()).containsExactly("yoy");
        assertThat(ask("取消同比")).isEqualTo(plain);
    }

    @Test
    void intersectsNewFiltersButNeverAcceptsPartOfAnUnknownPair() {
        seed();
        turn("限定大区为华东或省份为不存在的取值", EventType.CLARIFICATION);
        discardBefore("限定省份为浙江且渠道为推荐");
        var next = ask("限定省份为浙江且渠道为推荐");
        assertThat(next.filters().and()).hasSize(2);
        turn("限定渠道为搜索且渠道为直播", EventType.CLARIFICATION);
        discardBefore("本月呢");
        assertThat(ask("本月呢").filters()).isEqualTo(next.filters());
    }

    @Test
    void changingTheMetricOrMonthMustKeepTheSelectedValue() {
        F.agent.ask(sid, "上周上海成交额", owner);
        var replacement = ask("改查浙江的");
        assertThat(replacement.filters().value()).isEqualTo("浙江");
        var month = ask("时间调整到六月");
        assertThat(month.time().range().start()).isEqualTo(java.time.LocalDate.of(2026, 6, 1));
        assertThat(month.filters()).isEqualTo(replacement.filters());
        var swapped = ask("改看退款金额，其余不变");
        assertThat(swapped.metrics().getFirst().metric()).isEqualTo("refund_amount");
        assertThat(swapped.filters()).isEqualTo(replacement.filters());
        assertThat(ask("恢复到第二轮的查询")).isEqualTo(replacement);
        turn("改查未知指标", EventType.CLARIFICATION);
    }

    @Test
    void removesOnlyTheRequestedGroupingAndFilter() {
        F.agent.ask(sid, "上周各渠道成交额", owner);
        var grouped = ask("再按省份分组");
        var selected = ask("只留下直播的结果");
        assertThat(selected.dimensions()).isEqualTo(grouped.dimensions());
        var narrowed = ask("把省份分组移除，保留渠道分组");
        assertThat(narrowed.dimensions()).hasSize(1);
        assertThat(narrowed.filters()).isEqualTo(selected.filters());
        assertThat(ask("将直播限制删除").filters()).isNull();
    }

    @Test
    void editedDescriptionsNeverMentionRemovedOrReplacedMeasures() {
        var query =
                F.queries
                        .parser()
                        .parse(
                                """
                                {"version":"semq/v1","dataset":"ds_trade","metrics":["gmv","order_cnt"],"time":{"range":"last_week"}}
                                """);
        F.events.append(
                sid,
                EventType.ANSWER,
                Map.of(
                        "query", query,
                        "result", F.queries.execute(query, owner),
                        "understood", List.of("计算：GMV", "合计：订单数")));
        turn("再按渠道分组", EventType.ANSWER);
        var dated = turn("上月呢", EventType.ANSWER);
        assertThat(dated.payload().get("understood").toString()).contains("计算：GMV", "合计：订单数");
        var changed = turn("第二列改成退款金额", EventType.ANSWER);
        assertThat(changed.payload().get("understood").toString())
                .contains("指标：GMV", "指标：退款金额")
                .doesNotContain("订单数");
        var only = turn("只看第二列", EventType.ANSWER);
        assertThat(only.payload().get("understood").toString())
                .contains("指标：退款金额")
                .doesNotContain("GMV", "订单数");
    }

    @Test
    void selectingByPositionWorksOnlyForThePreviousVisibleMetrics() {
        F.agent.ask(sid, "上周成交额和订单数", owner);
        var changed = ask("第二列改成退款金额");
        assertThat(changed.metrics().get(1).metric()).isEqualTo("refund_amount");
        turn("第三列改为订单数", EventType.CLARIFICATION);
        discardBefore("只看第二列");
        assertThat(ask("只看第二列").metrics()).containsExactly(changed.metrics().get(1));
    }

    @Test
    void namedGroupsAndMetricsKeepOnlyTheConfirmedState() {
        F.agent.ask(sid, "上月各渠道成交额", owner);
        var two = ask("只看渠道为推荐和搜索");
        assertThat(two.filters().value()).isEqualTo(List.of("推荐", "搜索"));
        var one = ask("把搜索排除掉，只留推荐");
        assertThat(one.filters().value()).isEqualTo("推荐");
        turn("把推荐排除掉，只留搜索", EventType.CLARIFICATION);
        discardBefore("再按金额从低到高看");
        var ranked = ask("再按金额从低到高看");
        assertThat(ranked.orderBy().getFirst().desc()).isFalse();
        var reversed = ask("顺序倒过来，改看最高的两个渠道");
        assertThat(reversed.limit()).isEqualTo(2);
        assertThat(reversed.filters()).isEqualTo(one.filters());
        assertThat(reversed.orderBy().getFirst().desc()).isTrue();
    }

    @Test
    void keepsLegacyRemovalAndRankingSemantics() {
        F.agent.ask(sid, "上周各省成交额", owner);
        var ranked = ask("只看前两名");
        assertThat(ranked.dimensions())
                .extracting(SemanticQuery.DimensionRef::dimension)
                .containsExactly("province");
        assertThat(ranked.limit()).isEqualTo(2);
        var filtered = ask("只看超过500元的");
        assertThat(filtered.having()).isNotNull();
        assertThat(ask("去掉数值条件").having()).isNull();
    }

    @Test
    void ordinaryAnswersKeepTheirGroupingWhenTheNextTurnNarrowsIt() {
        F.agent.ask(sid, "上月成交额", owner);
        var grouped = ask("按渠道分组");
        var filtered = ask("只看推荐");
        assertThat(filtered.dimensions()).isEqualTo(grouped.dimensions()).hasSize(1);
        assertThat(filtered.filters().value()).isEqualTo("推荐");
        assertThat(ask("上周呢").filters()).isEqualTo(filtered.filters());
    }

    @Test
    void rejectsUnknownValuesDuplicatesAndStaleHistory() {
        seed();
        turn("上月，昨天", EventType.CLARIFICATION);
        turn("只看大区为不存在的值", EventType.CLARIFICATION);
        turn("只看大区为华东，排除大区为华东", EventType.CLARIFICATION);
        turn("恢复到第8轮", EventType.CLARIFICATION);
    }

    @Test
    void ratioBindsVisibleDimensionAndDoesNotFilterTheWholeQuery() {
        var model = F.semantics.current(owner);
        var ds = model.dataset("ds_trade").orElseThrow();
        for (String question : List.of("上月华东大区的成交额在全部成交额中占比", "上周渠道是搜索的成交额占总成交额几成")) {
            var hit = SpokenQuery.read(question, model, ds, owner, F.queries);
            assertThat(hit).as(question).isNotNull();
            var q = hit.query();
            assertThat(q.filters()).isNull();
            assertThat(q.metrics().getFirst().projection().operation()).isEqualTo("subset");
            assertThat(q.metrics().getLast().metric()).isEqualTo("gmv");
            assertThat(F.queries.execute(q, owner).rows()).isNotEmpty();
        }
        assertThat(SpokenQuery.read("上月成交额和订单数相比占多少", model, ds, owner, F.queries)).isNull();
    }
}
