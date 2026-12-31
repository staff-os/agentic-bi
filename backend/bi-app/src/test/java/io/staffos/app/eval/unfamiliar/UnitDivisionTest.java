package io.staffos.app.eval.unfamiliar;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 只说单位的相除、注释里的取值名称，以及取值前的动作字。 */
class UnitDivisionTest {
    private static final BusinessCase BUSINESS = new BusinessCase("scrapyard");

    @AfterAll
    static void close() {
        BUSINESS.close();
    }

    private static BigDecimal last(java.util.Map<String, Object> row) {
        return new BigDecimal(String.valueOf(row.values().stream().toList().getLast()));
    }

    @ParameterizedTest
    @CsvSource({
        "本月平均每吨货的运输费是多少, scrap, sum(haul_fee)/sum(scrap_weight), 1=1",
        "本月每吨运输费是多少, scrap, sum(haul_fee)/sum(scrap_weight), 1=1",
        "本月废钢平均每吨的运输费, scrap, sum(haul_fee)/sum(scrap_weight), scrap_kind='废钢'",
        "本月平均每度电收多少电费, power, sum(power_fee)/sum(power_used), 1=1",
        "本月平均每台的电费, power, sum(power_fee)/sum(machine_count), 1=1",
        "本月用转账结算的运输费, scrap, sum(haul_fee), settle_mode=2",
        "本月废纸走专线的运输费, scrap, sum(haul_fee), scrap_kind='废纸' and haul_mode='专线'"
    })
    void readsTheWholeQuestion(String question, String table, String value, String where) {
        var reply = BUSINESS.ask(List.of(question));
        assertThat(reply.answered()).as(reply.text()).isTrue();
        assertThat(reply.rows()).hasSize(1);
        var gold = BUSINESS.gold("select " + value + " from " + table + " where " + where);
        assertThat(last(reply.rows().getFirst()))
                .isCloseTo(
                        new BigDecimal(String.valueOf(gold.getFirst().getFirst())),
                        Offset.offset(new BigDecimal("0.0001")));
    }

    @Test
    void groupsDivideTheirOwnTotals() {
        var rows = BUSINESS.ask(List.of("本月各车间平均每度电的电费")).rows();
        var gold =
                BUSINESS.gold(
                        "select workshop, sum(power_fee)/sum(power_used) from power group by"
                                + " workshop");
        assertThat(rows).hasSameSizeAs(gold);
        for (var expected : gold) {
            assertThat(rows)
                    .anySatisfy(row -> {
                        assertThat(row.values()).contains(expected.getFirst());
                        assertThat(last(row))
                                .isCloseTo(
                                        new BigDecimal(String.valueOf(expected.getLast())),
                                        Offset.offset(new BigDecimal("0.0001")));
                    });
        }
    }

    /** 「每天」按日期分组，不能除以运转天数。 */
    @Test
    void daysAreAGroupingNotADivisor() {
        var rows = BUSINESS.ask(List.of("本月每天的电费")).rows();
        var gold =
                BUSINESS.gold(
                        "select reading_date, sum(power_fee) from power group by reading_date order"
                                + " by 1");
        assertThat(rows.stream().map(UnitDivisionTest::last))
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactlyInAnyOrderElementsOf(
                        gold.stream()
                                .map(r -> new BigDecimal(String.valueOf(r.getLast())))
                                .toList());
    }

    /** 计数单位没有说「平均」时，可能是按对象列出。 */
    @Test
    void countUnitsNeedAnAverage() {
        var reply = BUSINESS.ask(List.of("本月每台的电费"));
        if (reply.answered()) {
            assertThat(reply.rows().getFirst()).doesNotContainKey("metric_ratio");
        }
    }

    /** 分母不唯一、单位不存在，或单位后面还有没读懂的对象时都要追问。 */
    @ParameterizedTest
    @ValueSource(
            strings = {"本月平均每吨的送粮费", "本月平均每公里的运输费", "本月平均每吨玻璃的运输费", "本月平均每度电的运输费", "本月用支票结算的运输费"})
    void asksWhenTheDivisorIsNotCertain(String question) {
        var reply = BUSINESS.ask(List.of(question));
        assertThat(reply.answered()).as(question + " " + reply.rows()).isFalse();
    }
}
