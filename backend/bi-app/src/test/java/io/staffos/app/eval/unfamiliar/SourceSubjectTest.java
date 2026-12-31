package io.staffos.app.eval.unfamiliar;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.DatasetChoices.Mode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 数据集名称开头的词说的是这份数据本身。名称并列了两个范围时，只说一个就是另加的条件。 */
class SourceSubjectTest {
    private static final BusinessCase PLAIN = new BusinessCase("scrapyard");
    private static final BusinessCase CHOOSING = new BusinessCase("scrapyard");

    @BeforeAll
    static void open() {
        CHOOSING.choosing(Mode.ACTIVE, new ArrayList<>());
    }

    @AfterAll
    static void close() {
        PLAIN.close();
        CHOOSING.close();
    }

    @ParameterizedTest
    @CsvSource({
        "本月剧场灯具检测费, sum(check_fee), 1=1",
        "本月剧场灯具检测数量一共多少台, sum(lamp_count), 1=1",
        "本月追光灯的剧场灯具检测费, sum(check_fee), lamp_type='追光灯'",
        "本月剧场加急的灯具检测费, sum(check_fee), note='剧场加急'",
        "2026年12月5日到12日（含首尾）的灯具检测费, sum(check_fee), check_date between '2026-12-05'"
                + " and '2026-12-12'"
    })
    void namesTheSource(String question, String value, String where) {
        var gold = gold(value, where);
        for (var business : List.of(PLAIN, CHOOSING)) {
            var reply = business.ask(List.of(question));
            assertThat(reply.answered()).as(reply.text()).isTrue();
            assertThat(reply.rows()).hasSize(1);
            assertThat(new BigDecimal(String.valueOf(last(reply)))).isEqualByComparingTo(gold);
        }
    }

    private static BigDecimal gold(String value, String where) {
        var rows = PLAIN.gold("select " + value + " from lamp where " + where);
        return new BigDecimal(String.valueOf(rows.getFirst().getFirst()));
    }

    private static Object last(BusinessCase.Reply reply) {
        return reply.rows().getFirst().values().stream().toList().getLast();
    }

    /** 「线上订单金额」不能返回线上线下的总额。 */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "本月线上订单金额",
                "本月线下订单金额",
                "本月线下的订单金额",
                "本月线上订单数",
                "本月线下订单数",
                "本月室外灯具检测费",
                "本月非剧场灯具检测费",
                "本月除剧场灯具外的检测费",
                "2026年12月5日到12日（不含首尾）的灯具检测费"
            })
    void asksWhenTheScopeIsNarrower(String question) {
        for (var business : List.of(PLAIN, CHOOSING)) {
            var reply = business.ask(List.of(question));
            assertThat(reply.answered()).as(question + " " + reply.rows()).isFalse();
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = Mode.class,
            names = {"OFF", "ACTIVE"})
    void bothScopesTogetherAreTheWhole(Mode mode) {
        var business = mode == Mode.OFF ? PLAIN : CHOOSING;
        var reply = business.ask(List.of("本月线上线下订单金额"));
        assertThat(reply.answered()).as(reply.text()).isTrue();
    }
}
