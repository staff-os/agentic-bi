package io.staffos.app.eval.unfamiliar;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 「按车队驻地城市」按城市分组，车队只说明是谁的城市。轮胎类别不属于车队，仍按两层分组。另外点名车队时也按车队分组。 */
class GroupOwnerTest {
    private static final BusinessCase BUSINESS = new BusinessCase("scrapyard");

    @AfterAll
    static void close() {
        BUSINESS.close();
    }

    @ParameterizedTest
    @CsvSource({
        "本月按车队驻地城市统计换胎费, home_city",
        "本月按车队的驻地城市统计换胎费, home_city",
        "本月按驻地城市统计换胎费, home_city",
        "本月按车队统计换胎费, depot_name",
        "本月按车队和驻地城市统计换胎费, depot_name;home_city",
        "本月按车队轮胎类别统计换胎费, depot_name;tire_kind",
        "本月按车队驻地城市和车队统计换胎费, home_city;depot_name",
        "本月按车队驻地城市、车队统计换胎费, home_city;depot_name",
        "本月按车队和车队驻地城市统计换胎费, depot_name;home_city",
        "本月按车队驻地城市统计各车队的换胎费, home_city;depot_name",
        "本月每个车队按车队驻地城市统计换胎费, depot_name;home_city",
        "本月按车队驻地城市和轮胎类别统计换胎费, home_city;tire_kind",
        "本月车队换胎费按车队驻地城市统计, home_city",
        "本月按轮胎类别、车队和车队驻地城市统计换胎费, tire_kind;depot_name;home_city"
    })
    void groupsByWhatIsAsked(String question, String columns) {
        String by = columns.replace(';', ',');
        var reply = BUSINESS.ask(List.of(question));
        assertThat(reply.answered()).as(reply.text()).isTrue();
        var gold = BUSINESS.gold("select " + by + ", sum(change_fee) from tire group by " + by);
        assertThat(reply.rows()).hasSameSizeAs(gold);
        for (var expected : gold) {
            assertThat(reply.rows())
                    .anySatisfy(row -> {
                        assertThat(row.values())
                                .containsAll(expected.subList(0, expected.size() - 1));
                        assertThat(row.values().stream().map(String::valueOf))
                                .anyMatch(v ->
                                        v.matches("[0-9.]+")
                                                && new BigDecimal(v)
                                                                .compareTo(
                                                                        new BigDecimal(
                                                                                String.valueOf(
                                                                                        expected
                                                                                                .getLast())))
                                                        == 0);
                    });
        }
    }
}
