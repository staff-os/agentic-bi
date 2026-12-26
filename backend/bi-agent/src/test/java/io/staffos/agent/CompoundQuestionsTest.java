package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 指标比值、连续变化、按变化排名和「或」条件：能算的按原意执行，说不清的一律追问。 */
class CompoundQuestionsTest {
    private static final AgentFixture F = new AgentFixture();
    private final Scope sam = DemoModel.steward("sam");

    private ParseOutcome parse(String q, QuestionFrame previous) {
        return F.rules.parse(q, F.semantics.current(), sam, new Turn(previous, null));
    }

    private QuestionFrame ask(String q) {
        return understood(parse(q, null), q);
    }

    private static QuestionFrame understood(ParseOutcome o, String q) {
        assertThat(o).as(q + " " + o).isInstanceOf(ParseOutcome.Understood.class);
        return ((ParseOutcome.Understood) o).frame();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上周各渠道退款金额占GMV的比例",
                "上周退款金额除以GMV",
                "上周各渠道退款金额与GMV之比",
                "连续3周GMV下降的省份",
                "GMV连续2个月上升的渠道",
                "上周GMV环比降幅最大的3个省份",
                "上周GMV环比增长数量最多的3个省份",
                "上周华东或者直播的GMV"
            })
    void survivesTheRoundTripAndRuns(String q) {
        QuestionFrame f = ask(q);
        // 比例和变化排名记在 calc 与 by，其余组合条件记在 extra。
        assertThat(
                        f.extra().equals(io.staffos.agent.nlq.Extra.NONE)
                                && f.calc() == null
                                && f.by() == null)
                .as(q)
                .isFalse();
        assertThat(QuestionFrame.fromMap(f.toMap())).isEqualTo(f.withUnderstood(List.of()));
        assertThat(f.expresses(f.toQuery())).isTrue();
        F.queries.execute(f.toQuery(), F.semantics.current(), sam);
    }

    @ParameterizedTest
    @CsvSource({
        "上周GMV下降最多的3个省份, 要和哪一期比较",
        "本月GMV连续3周下降的省份, 不能同时指定时间",
        "上周GMV和订单数连续3周下降的省份, 只能看一个指标",
        "上周华东或者新客的GMV, 或"
    })
    void asksWhenTheMeaningIsOpen(String q, String expected) {
        ParseOutcome o = parse(q, null);
        assertThat(o).as(q + " " + o).isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(((ParseOutcome.Clarify) o).question()).contains(expected.split("，")[0]);
    }

    @Test
    void followUpsKeepOrRefuseCompoundConditions() {
        var byChannel = ask("上周各渠道退款金额");
        var ratio = understood(parse("占GMV的比例呢", byChannel), "占GMV的比例呢");
        assertThat(ratio.metrics()).containsExactly("refund_amount", "gmv");
        assertThat(ratio.dimensions()).isEqualTo(byChannel.dimensions());
        assertThat(ratio.calc()).isEqualTo("ratio");

        var either = ask("上周华东或者直播的GMV");
        assertThat(parse("那华南呢", either)).isInstanceOf(ParseOutcome.Clarify.class);

        var top = ask("上周GMV最高的3个省份");
        var bottom = understood(parse("最低的呢", top), "最低的呢");
        assertThat(bottom.ascending()).isTrue();
        assertThat(bottom.top()).isEqualTo(3);
        assertThat(parse("最小的呢", ask("上周GMV环比降幅最大的3个省份"))).isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(parse("最低的呢", ask("上周GMV"))).isInstanceOf(ParseOutcome.Clarify.class);
    }

    /** 「各类渠道」就是按「渠道类型」分组，漏掉会只给合计。说的是渠道本身时仍按渠道分组。 */
    @Test
    void kindsOfAThingAreItsType() {
        SemanticModel model = F.semantics.current();
        Dimension channel = model.dimension("channel").orElseThrow();
        SemanticModel typed =
                model.toBuilder()
                        .putDimension(
                                new Dimension(
                                        channel.key(),
                                        "渠道类型",
                                        List.of(),
                                        channel.domain(),
                                        channel.type(),
                                        channel.parent(),
                                        channel.values()))
                        .build();
        for (String q : List.of("上周各类渠道的GMV", "上周每种渠道的GMV", "上周哪类渠道GMV最高", "上周各类渠道分别有多少GMV")) {
            assertThat(understood(F.rules.parse(q, typed, sam, Turn.NEW), q).dimensions())
                    .as(q)
                    .containsExactly("channel");
        }
        assertThat(F.rules.parse("上周各类门店的GMV", typed, sam, Turn.NEW))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(ask("上周各渠道的GMV").dimensions()).containsExactly("channel");
    }
}
