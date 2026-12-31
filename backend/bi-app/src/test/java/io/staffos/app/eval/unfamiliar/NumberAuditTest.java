package io.staffos.app.eval.unfamiliar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.app.eval.unfamiliar.NumberAudit.Order;
import io.staffos.app.eval.unfamiliar.NumberAudit.Reference;
import io.staffos.app.eval.unfamiliar.NumberAudit.Verdict;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NumberAuditTest {
    private static final List<String> COLUMNS = List.of("shop", "paid");
    private static final List<String> SOURCES = List.of("payments");
    private static final List<String> CALIBERS = List.of("paid@v1");

    private static Reference reference(Order order, List<List<Object>> rows) {
        return new Reference(COLUMNS, SOURCES, CALIBERS, order, rows);
    }

    @Test
    void distinguishesOrderedRowsAndRepeatedRowsWithoutDiscardingScaleErrors() {
        List<List<Object>> rows =
                List.of(List.of("A", 12), List.of("A", 12), List.of("B", new BigDecimal("12.01")));
        var sorted = reference(Order.ORDERED, rows);
        var bag = reference(Order.MULTISET, rows);
        Map<String, Object> a = Map.of("shop", "A", "paid", new BigDecimal("12.00"));
        Map<String, Object> b = Map.of("shop", "B", "paid", 12.01);
        assertThat(NumberAudit.compare(sorted, COLUMNS, List.of(a, a, b)))
                .isEqualTo(Verdict.VERIFIED);
        assertThat(NumberAudit.compare(sorted, COLUMNS, List.of(a, b, a)))
                .isEqualTo(Verdict.WRONG_ORDER);
        assertThat(NumberAudit.compare(bag, COLUMNS, List.of(a, b, a))).isEqualTo(Verdict.VERIFIED);
        assertThat(NumberAudit.compare(bag, COLUMNS, List.of(b, b, a)))
                .isEqualTo(Verdict.WRONG_ROWS);
        assertThat(NumberAudit.compare(bag, COLUMNS.reversed(), List.of(a, a, b)))
                .isEqualTo(Verdict.WRONG_COLUMNS);
        var more =
                Map.<String, Object>of("shop", "B", "paid", new BigDecimal("12.010000000000001"));
        assertThat(NumberAudit.compare(bag, COLUMNS, List.of(a, a, more)))
                .isEqualTo(Verdict.WRONG_ROWS);
        var invalid = Map.<String, Object>of("shop", "B", "paid", Double.NaN);
        assertThat(NumberAudit.compare(bag, COLUMNS, List.of(a, a, invalid)))
                .isEqualTo(Verdict.WRONG_ROWS);
    }

    @Test
    void distinguishesMissingReferenceAndMissingValueFromEmptyAndZero() {
        var columns = List.of("paid");
        var expected =
                new Reference(
                        columns,
                        SOURCES,
                        CALIBERS,
                        Order.MULTISET,
                        List.of(Collections.singletonList(null)));
        assertThat(
                        NumberAudit.compare(
                                expected, columns, List.of(Collections.singletonMap("paid", null))))
                .isEqualTo(Verdict.VERIFIED);
        assertThat(NumberAudit.compare(expected, columns, List.of(Map.of("paid", 0))))
                .isEqualTo(Verdict.WRONG_ROWS);
        assertThat(NumberAudit.compare(expected, columns, List.of(Map.of())))
                .isEqualTo(Verdict.WRONG_ROWS);
        assertThat(NumberAudit.compare(expected, columns, List.of())).isEqualTo(Verdict.WRONG_ROWS);
        var empty = reference(Order.ORDERED, List.of());
        assertThat(NumberAudit.check(null, null, List.of())).isEqualTo(Verdict.NO_REFERENCE);
        assertThat(NumberAudit.check(empty, null, List.of())).isEqualTo(Verdict.NO_RESULT);
        assertThat(NumberAudit.compare(empty, COLUMNS, List.of())).isEqualTo(Verdict.VERIFIED);
        assertThat(NumberAudit.compare(empty, COLUMNS.reversed(), List.of()))
                .isEqualTo(Verdict.WRONG_COLUMNS);
        assertThatThrownBy(() -> reference(Order.ORDERED, List.of(List.of(12))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void checksEveryTurnAgainstRawLedgerAfterAutomaticModeling() {
        try (var business = new BusinessCase("tables", "garage")) {
            var turns =
                    business.conversation(List.of("上个月高新店的工时费合计是多少", "南站店呢"), List.of("rp_order"));
            var shops = List.of("高新店", "南站店");
            assertThat(turns).hasSameSizeAs(shops);
            for (int i = 0; i < turns.size(); i++) {
                var reply = turns.get(i);
                var rows =
                        business.gold(
                                "select sum(labor_fee) from o where d between date '2026-11-01' "
                                        + "and date '2026-11-30' and branch='"
                                        + shops.get(i)
                                        + "'");
                var expected =
                        new Reference(
                                List.of("rp_order_labor_fee"),
                                List.of("rp_order"),
                                List.of("rp_order_labor_fee@v1"),
                                Order.MULTISET,
                                rows);
                assertThat(NumberAudit.check(expected, reply.result(), reply.rows()))
                        .as("第 %d 轮", i + 1)
                        .isEqualTo(Verdict.VERIFIED);
            }
        }
    }
}
