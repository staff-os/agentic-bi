package io.staffos.app.eval.unfamiliar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.staffos.query.compile.QueryPeriods;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 新时间策略的独立工程回归。使用未指定周期的真实业务模型和原表 SQL，不沿用历史题集的默认窗口。 */
class BusinessPeriodTest {
    @Test
    void unconfiguredModelUsesBusinessMonthAndCanChangePeriod() {
        try (var business = new BusinessCase("tables", "garage")) {
            var key = List.of("rp_order");
            var initial = business.ask(List.of("高新店的工时费合计是多少"), key);
            check(business, initial, "2026-12-01", "2026-12-15", "高新店");
            var next = business.ask(List.of("高新店的工时费合计是多少", "南站店呢"), key);
            check(business, next, "2026-12-01", "2026-12-15", "南站店");
            var explicit = business.ask(List.of("上个月南站店的工时费合计是多少"), key);
            check(business, explicit, "2026-11-01", "2026-11-30", "南站店");
            var unknown = business.ask(List.of("平均配件费是多少"), key);
            assertThat(unknown.type()).isEqualTo("clarification");
            assertThat(unknown.text()).contains("时间范围");
            assertThat(unknown.result()).isNull();
        }
    }

    @Test
    void rollingBusinessCalendarDoesNotChangeExplicitDates() {
        var periods = new QueryPeriods(Map.of(), Map.of("t1", 10));
        try (var business = new BusinessCase("tables", "garage", periods)) {
            var key = List.of("rp_order");
            var initial = business.ask(List.of("高新店的工时费合计是多少"), key);
            check(business, initial, "2026-12-06", "2026-12-15", "高新店");
            var explicit = business.ask(List.of("近10天高新店的工时费合计是多少"), key);
            check(business, explicit, "2026-12-05", "2026-12-14", "高新店");
        }
    }

    private static void check(
            BusinessCase business, BusinessCase.Reply reply, String from, String to, String shop) {
        assertThat(reply.answered()).as(reply.text()).isTrue();
        var dates = reply.result().lineage().resolvedTime();
        assertThat(dates.start()).hasToString(from);
        assertThat(dates.end()).hasToString(to);
        var gold =
                business.gold(
                        "select sum(labor_fee) from o where d between date '"
                                + from
                                + "' and date '"
                                + to
                                + "' and branch='"
                                + shop
                                + "'");
        double expected = ((Number) gold.getFirst().getFirst()).doubleValue();
        assertThat(reply.rows()).hasSize(1);
        assertThat(((Number) reply.rows().getFirst().values().iterator().next()).doubleValue())
                .isCloseTo(expected, within(0.001));
    }
}
