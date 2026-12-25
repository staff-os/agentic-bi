package io.staffos.freshness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

class FreshnessRuleTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static ZonedDateTime at(int month, int day, int hour, int minute) {
        return ZonedDateTime.of(2026, month, day, hour, minute, 0, 0, ZONE);
    }

    @Test
    void parsesAndDescribes() {
        FreshnessRule r = FreshnessRule.parse(" T+1 06:00 ").orElseThrow();
        assertThat(r).isEqualTo(new FreshnessRule(1, LocalTime.of(6, 0)));
        assertThat(r.text()).isEqualTo("T+1 06:00");
        assertThat(r.describe()).isEqualTo("每天 06:00 后应包含昨天的数据");
        assertThat(FreshnessRule.parse("T+0 00:00").orElseThrow().describe()).contains("今天");
        assertThat(FreshnessRule.parse("T+2 09:30").orElseThrow().describe()).contains("前天");
        assertThat(FreshnessRule.parse("T+5 09:30").orElseThrow().describe()).contains("5 天前");
        assertThat(FreshnessRule.parse("")).isEmpty();
        assertThat(FreshnessRule.parse(null)).isEmpty();
    }

    @Test
    void rejectsMalformedRules() {
        assertThat(FreshnessRule.problem("T+1 6:00")).contains("格式");
        assertThat(FreshnessRule.problem("daily")).contains("格式");
        assertThat(FreshnessRule.problem("T+8 06:00")).contains("最多延迟 7 天");
        assertThat(FreshnessRule.problem("T+1 25:00")).contains("00:00 到 23:59");
        assertThat(FreshnessRule.problem(" ")).isNull();
        assertThatThrownBy(() -> FreshnessRule.parse("T+9 06:00"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void hourlyRulesCountOnlyTheHoursThatProduceData() {
        FreshnessRule all = FreshnessRule.parse("H+2").orElseThrow();
        assertThat(all.text()).isEqualTo("H+2");
        assertThat(all.describe()).isEqualTo("应包含 2 小时前的数据");
        assertThat(all.expectedAt(at(12, 15, 10, 40))).isEqualTo("2026-12-15T08:00");
        assertThat(all.expectedAt(at(12, 15, 1, 0))).isEqualTo("2026-12-14T23:00");
        assertThat(all.expected(at(12, 15, 1, 0))).isEqualTo(LocalDate.of(2026, 12, 14));

        FreshnessRule shop = FreshnessRule.parse("H+1 08:00-22:00 @dt_hour").orElseThrow();
        assertThat(shop.text()).isEqualTo("H+1 08:00-22:00 @dt_hour");
        assertThat(shop.describe()).isEqualTo("每天 08:00-22:00 产生数据，应包含 1 小时前的数据（按分区列 dt_hour 检查）");
        assertThat(shop.expectedAt(at(12, 15, 12, 5))).isEqualTo("2026-12-15T11:00");
        // 夜间没有数据，不算延迟
        assertThat(shop.expectedAt(at(12, 15, 23, 30))).isEqualTo("2026-12-15T21:00");
        assertThat(shop.expectedAt(at(12, 15, 0, 30))).isEqualTo("2026-12-14T21:00");
        assertThat(shop.expectedAt(at(12, 15, 8, 30))).isEqualTo("2026-12-14T21:00");
        assertThat(shop.expectedAt(at(12, 15, 9, 0))).isEqualTo("2026-12-15T08:00");
        assertThat(shop.endOf(LocalDate.of(2026, 12, 14))).isEqualTo("2026-12-14T21:00");

        FreshnessRule daily = FreshnessRule.parse("T+1 06:00 @dt").orElseThrow();
        assertThat(daily.column()).isEqualTo("dt");
        assertThat(daily.text()).isEqualTo("T+1 06:00 @dt");
        assertThat(daily.expectedAt(at(12, 15, 7, 0))).isNull();
    }

    @Test
    void rejectsMalformedHourlyRules() {
        assertThat(FreshnessRule.problem("H+0")).contains("1 到 24 小时");
        assertThat(FreshnessRule.problem("H+25")).contains("1 到 24 小时");
        assertThat(FreshnessRule.problem("H+1 22:00-08:00")).contains("晚于开始时间");
        assertThat(FreshnessRule.problem("H+1 08:00-24:00")).contains("00:00 到 23:59");
        assertThat(FreshnessRule.problem("H+1 @dt; DROP TABLE x")).contains("格式");
        assertThat(FreshnessRule.problem("H+1 08:00-00:00")).isNull();
    }

    @Test
    void expectsTheDueDayOnlyAfterTheReadyTime() {
        FreshnessRule r = new FreshnessRule(1, LocalTime.of(6, 0));
        assertThat(r.expected(at(12, 15, 5, 59))).isEqualTo(LocalDate.of(2026, 12, 13));
        assertThat(r.expected(at(12, 15, 6, 0))).isEqualTo(LocalDate.of(2026, 12, 14));
        assertThat(r.expected(at(3, 1, 7, 0))).isEqualTo(LocalDate.of(2026, 2, 28));
        FreshnessRule sameDay = new FreshnessRule(0, LocalTime.MIDNIGHT);
        assertThat(sameDay.expected(at(12, 15, 0, 0))).isEqualTo(LocalDate.of(2026, 12, 15));
    }
}
