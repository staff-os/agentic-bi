package io.staffos.app.eval.unfamiliar;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.DatasetChoices;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 一个取值占全部的比例：记录可以不带「数」，分母可以只说「全部」，取值前可以带动作字。 */
class ShareOfWholeTest {
    private static final BusinessCase BUSINESS = new BusinessCase("scrapyard");

    @BeforeAll
    static void open() {
        BUSINESS.choosing(DatasetChoices.Mode.ACTIVE, new ArrayList<>());
    }

    @AfterAll
    static void close() {
        BUSINESS.close();
    }

    @ParameterizedTest
    @CsvSource({
        "本月专线的回收单占全部回收单的比例, scrap, 1, haul_mode='专线'",
        "本月走专线的回收单占全部回收单的比例, scrap, 1, haul_mode='专线'",
        "本月转账的回收单占全部的比例, scrap, 1, settle_mode=2",
        "本月用转账的运输费占全部运输费的比例, scrap, haul_fee, settle_mode=2",
        "本月废钢的运输费占整体的比例, scrap, haul_fee, scrap_kind='废钢'",
        "本月一车间的抄表单占全部抄表单的比例, power, 1, workshop='一车间'"
    })
    void dividesOneValueByTheWhole(String question, String view, String value, String where) {
        var reply = BUSINESS.ask(List.of(question));
        assertThat(reply.answered()).as(reply.text()).isTrue();
        assertThat(reply.rows()).hasSize(1);
        String sql = "select sum(case when %s then %s else 0 end) * 1.0 / sum(%s) from %s";
        var gold = BUSINESS.gold(sql.formatted(where, value, value, view));
        assertThat(new BigDecimal(String.valueOf(reply.rows().getFirst().get("metric_ratio"))))
                .isCloseTo(
                        new BigDecimal(String.valueOf(gold.getFirst().getFirst())),
                        Offset.offset(new BigDecimal("0.0001")));
    }

    /** 没有这个取值、分母是另一种单据、平均值没有占比，都要追问。 */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "本月支票的回收单占全部回收单的比例",
                "本月走支票的回收单占全部的比例",
                "本月废钢的回收单占全部抄表单的比例",
                "本月废钢的平均运输费占全部的比例"
            })
    void asksWhenThePartOrTheWholeIsNotKnown(String question) {
        var reply = BUSINESS.ask(List.of(question));
        assertThat(reply.answered()).as(question + " " + reply.rows()).isFalse();
    }
}
