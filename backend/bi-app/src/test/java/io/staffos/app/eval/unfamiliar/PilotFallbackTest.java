package io.staffos.app.eval.unfamiliar;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.MultilingualQueries.Mode;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 组合条件解析说不清时，规则能完整读懂的门槛问题照常回答，门槛少一个都不行。 */
class PilotFallbackTest {
    private static final BusinessCase BUSINESS = new BusinessCase("scrapyard");

    @BeforeAll
    static void open() {
        BUSINESS.piloting(Mode.ACTIVE);
    }

    @AfterAll
    static void close() {
        BUSINESS.close();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "本月哪些废品种类运输费超过2620元|select scrap_kind from scrap group by scrap_kind having"
                        + " sum(haul_fee) > 2620",
                "本月电费超过2500元的车间有哪些|select workshop from power group by workshop having"
                        + " sum(power_fee) > 2500"
            })
    void keepsTheLimit(String question, String sql) {
        var reply = BUSINESS.ask(List.of(question));
        assertThat(reply.answered()).as(reply.text()).isTrue();
        var gold = BUSINESS.gold(sql);
        assertThat(gold).isNotEmpty();
        assertThat(reply.rows()).hasSameSizeAs(gold);
        for (var expected : gold) {
            assertThat(reply.rows())
                    .anySatisfy(row -> assertThat(row.values()).contains(expected.getFirst()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"本月哪些废品种类运输费超过1500元且损耗超过3吨", "本月哪些车间损耗超过4000元"})
    void asksWhenALimitCannotBeRead(String question) {
        var reply = BUSINESS.ask(List.of(question));
        assertThat(reply.answered()).as(question + " " + reply.rows()).isFalse();
    }
}
