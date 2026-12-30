package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.SpokenQuery;
import io.staffos.agent.nlq.Turn;
import io.staffos.query.demo.DemoModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GroupingTermsTest {
    private static final AgentFixture F = new AgentFixture();
    private static final io.staffos.common.Scope USER = DemoModel.steward("reader");
    private static final io.staffos.semantic.model.SemanticModel MODEL = F.semantics.current(USER);

    private ParseOutcome.Understood read(String text) {
        return SpokenQuery.read(
                text, MODEL, MODEL.dataset("ds_trade").orElseThrow(), USER, F.queries);
    }

    @Test
    void assignedMembersDoNotBecomeAnAdditionalGroup() {
        var filtered = F.rules.parse("上周渠道为直播，按省份查看成交额", MODEL, USER, Turn.NEW);
        assertThat(filtered).isInstanceOf(ParseOutcome.Understood.class);
        var frame = ((ParseOutcome.Understood) filtered).frame();
        assertThat(frame.dimensions()).containsExactly("province");
        assertThat(frame.filters()).containsKey("channel");
    }

    @Test
    void explicitUnknownGroupCannotBecomeOneTotal() {
        var total = read("上周成交额");
        for (String text : java.util.List.of("按楼层分组看上周成交额", "上周分别按站点列出成交额", "上周按照班次分别统计成交额")) {
            assertThat(OutputRequirements.check(text, total, MODEL))
                    .isInstanceOf(ParseOutcome.Clarify.class);
        }
        assertThat(OutputRequirements.check("上周按渠道分组看成交额", read("上周各渠道成交额"), MODEL))
                .isInstanceOf(ParseOutcome.Understood.class);
        assertThat(io.staffos.agent.nlq.GroupingTerms.conflicts("不用按渠道分组", total.query(), MODEL))
                .isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"上周各渠道成交额，数值小的在前", "上周各渠道成交额，金额高的在前", "上周各渠道成交额升序"})
    void unlimitedOrderingSurvivesSavedContextAndPeriodChange(String text) {
        var answer = read(text);
        assertThat(answer).isNotNull();
        var order = answer.query().orderBy();
        assertThat(order).hasSize(1);
        assertThat(order.getFirst().desc()).isEqualTo(text.contains("高的在前"));
        var saved = io.staffos.agent.nlq.QuestionFrame.fromMap(answer.frame().toMap());
        assertThat(saved.toQuery().orderBy()).isEqualTo(order);
        var changed =
                (ParseOutcome.Understood) F.rules.parse("那上月呢", MODEL, USER, new Turn(saved, null));
        assertThat(changed.query().time().range().relative()).isEqualTo("last_month");
        assertThat(changed.query().orderBy()).isEqualTo(order);
        assertThat(changed.query().limit()).isNull();
        var cleared =
                (ParseOutcome.Understood)
                        F.rules.parse("不排名", MODEL, USER, new Turn(changed.frame(), null));
        assertThat(cleared.query().orderBy()).isEmpty();
    }

    @Test
    void groupedOutputsRetainScopeCountAndDirection() {
        var original = read("昨日的成交额有多少，暂时不必减去退款金额");
        assertThat(original.frame().metrics()).containsExactly("gmv");
        assertThat(read("上月的成交额有多少，不必减去未知指标")).isNull();
        assertThat(read("上一个月各渠道成交额由低往高看").query().orderBy().getFirst().desc()).isFalse();
        var bottom = read("只保留成交额最低的两个渠道，取上月的数据，低的在前");
        assertThat(bottom.query().limit()).isEqualTo(2);
        assertThat(bottom.query().orderBy().getFirst().desc()).isFalse();
        var all = read("上月所有渠道按退款金额由多往少排，不要只列第一名");
        assertThat(all.query().limit()).isNull();
        assertThat(all.query().orderBy().getFirst().desc()).isTrue();
        var pair = read("上周不同省份的成交额和退款金额一起展示，两个指标都要");
        assertThat(pair.frame().dimensions()).containsExactly("province");
        assertThat(pair.frame().metrics()).containsExactly("gmv", "refund_amount");
        var top = read("上周去掉直播后，各省份成交额合计从高往低列，取前三名");
        assertThat(top.frame().excluded()).containsEntry("channel", java.util.List.of("直播"));
        assertThat(top.query().limit()).isEqualTo(3);
        assertThat(top.query().orderBy().getFirst().desc()).isTrue();
        var other =
                SpokenQuery.read(
                        "昨天所有品类按期末库存从低到高排，全部展示",
                        MODEL,
                        MODEL.dataset("ds_inventory").orElseThrow(),
                        USER,
                        F.queries);
        assertThat(other.query().limit()).isNull();
        assertThat(other.query().orderBy().getFirst().desc()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上周所有渠道按成交额从低到高排，取头三名，全部展示",
                "上周不同渠道的成交额和退款金额一起展示，三列都要",
                "上周各渠道成交额合计升序排列，未知范围",
                "上周去掉未知后，各省份成交额合计从高往低列，取前三名",
                "只留退款金额最高的三个渠道，上月低的在前"
            })
    void conflictingOrUnknownRequirementsMustNotDisappear(String text) {
        assertThat(read(text)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"9月1日到4日，按省份列成交额，不细分渠道", "上月按省份的退款金额，不分渠道", "昨天按省份的支付转化率，不拆渠道"})
    void excludeOnlyTheSpecifiedDimension(String text) {
        var result = F.rules.parse(text, MODEL, USER, Turn.NEW);
        assertThat(result).isInstanceOf(ParseOutcome.Understood.class);
        var known = (ParseOutcome.Understood) result;
        assertThat(known.frame().dimensions()).containsExactly("province");
        assertThat(OutputRequirements.check(text, result, MODEL))
                .isInstanceOf(ParseOutcome.Understood.class);
    }

    @Test
    void rejectWrongGroupFromAnyPath() {
        var byChannel = F.rules.parse("上月各渠道的GMV", MODEL, USER, Turn.NEW);
        assertThat(byChannel).isInstanceOf(ParseOutcome.Understood.class);
        for (String text :
                java.util.List.of(
                        "上月GMV，不细分渠道",
                        "上月GMV不按省份和渠道",
                        "上月不分组",
                        "上月GMV，不要再按流量渠道分组",
                        "上月按渠道查GMV，不按渠道")) {
            assertThat(OutputRequirements.check(text, byChannel, MODEL))
                    .as(text)
                    .isInstanceOf(ParseOutcome.Clarify.class);
        }
        var byCategory = F.rules.parse("昨天各品类的期末库存", MODEL, USER, Turn.NEW);
        assertThat(byCategory).isInstanceOf(ParseOutcome.Understood.class);
        assertThat(OutputRequirements.check("昨天期末库存，不拆分类目", byCategory, MODEL))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(OutputRequirements.check("昨天各品类的期末库存，不分大区", byCategory, MODEL))
                .isInstanceOf(ParseOutcome.Understood.class);
    }
}
