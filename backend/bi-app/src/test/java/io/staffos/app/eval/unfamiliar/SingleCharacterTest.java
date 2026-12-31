package io.staffos.app.eval.unfamiliar;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 只有一个字的条件。对得上取值就筛选，对不上就追问，任何情况下都不能悄悄返回全部合计。 */
class SingleCharacterTest {
    private static final BusinessCase BUSINESS = new BusinessCase("nursery");

    @AfterAll
    static void close() {
        BUSINESS.close();
    }

    private static BigDecimal figure(BusinessCase.Reply reply) {
        assertThat(reply.answered()).as(reply.text()).isTrue();
        assertThat(reply.rows()).hasSize(1);
        return new BigDecimal(
                String.valueOf(reply.rows().getFirst().values().stream().toList().getLast()));
    }

    private static BigDecimal gold(String sql) {
        return new BigDecimal(String.valueOf(BUSINESS.gold(sql).getFirst().getFirst()));
    }

    @ParameterizedTest
    @CsvSource({
        "本月松的苗木销售额, sale, sale_amount, species='松'",
        "这个月松的苗木销售额收了多少钱, sale, sale_amount, species='松'",
        "这个月女的体检费收了多少钱, exam, checkup_fee, gender='女'",
        "松的苗木销售额本月是多少, sale, sale_amount, species='松'",
        "本月性别为女的体检费, exam, checkup_fee, gender='女'",
        "本月风险等级为高的体检费, exam, checkup_fee, risk_level='高'",
        "本月中的体检费, exam, checkup_fee, risk_level='中'",
        "这个月苗木销售额收了多少钱, sale, sale_amount, 1=1",
        "这个月体检费花了多少钱, exam, checkup_fee, 1=1",
        "本月总共花多少体检费, exam, checkup_fee, 1=1",
        "体检费本月收多少钱, exam, checkup_fee, 1=1",
        "本月体检费够吗, exam, checkup_fee, 1=1",
        "本月体检费出个报表, exam, checkup_fee, 1=1"
    })
    void filtersByTheValue(String question, String table, String column, String where) {
        assertThat(figure(BUSINESS.ask(List.of(question))))
                .isEqualByComparingTo(
                        gold("select sum(" + column + ") from " + table + " where " + where));
    }

    /** 取值不存在、位置无法确认或被否定时，宁可追问。 */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "本月柏的苗木销售额",
                "本月红的体检费",
                "这个月柏的苗木销售额收了多少钱",
                "柏本月的苗木销售额",
                "本月风险等级为急的体检费",
                "本月急的体检费",
                "本月不是松的苗木销售额"
            })
    void asksInsteadOfDroppingTheWord(String question) {
        var reply = BUSINESS.ask(List.of(question));
        assertThat(reply.answered()).as(question + " " + reply.rows()).isFalse();
    }

    /** 并列的单字取值一起筛选，不能只留下其中一个。 */
    @Test
    void listsKeepEveryValue() {
        var gold = gold("select sum(sale_amount) from sale where species in ('松','竹')");
        var rows = BUSINESS.ask(List.of("本月松、竹的苗木销售额")).rows();
        var total =
                rows.stream()
                        .map(r -> String.valueOf(r.get("seedling_sale_sale_amount")))
                        .map(BigDecimal::new)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(total).isEqualByComparingTo(gold);
    }

    @Test
    void followUpsKeepTheSingleCharacterValue() {
        var turns = BUSINESS.conversation(List.of("本月松的苗木销售额", "那竹的呢"), List.of());
        assertThat(figure(turns.getFirst()))
                .isEqualByComparingTo(gold("select sum(sale_amount) from sale where species='松'"));
        var second = turns.getLast();
        if (second.answered()) {
            assertThat(figure(second))
                    .isEqualByComparingTo(
                            gold("select sum(sale_amount) from sale where species='竹'"));
        }
    }
}
