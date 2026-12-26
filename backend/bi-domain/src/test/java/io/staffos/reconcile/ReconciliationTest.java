package io.staffos.reconcile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.reconcile.Reconciliation.Entry;
import io.staffos.reconcile.Reconciliation.Partition;
import io.staffos.reconcile.Reconciliation.ReconcileDefinition;
import io.staffos.reconcile.Reconciliation.RunState;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReconciliationTest {
    private static final ReconcileDefinition RULE =
            new ReconcileDefinition(
                    "receipt",
                    "control",
                    "expected",
                    "area",
                    "region",
                    YearMonth.of(2026, 3),
                    "CNY",
                    2,
                    RoundingMode.HALF_UP,
                    Partition.ALL,
                    "R03");

    private static Entry amount(String key, String amount) {
        return new Entry(key, new BigDecimal(amount));
    }

    private static final Entry TOTAL = amount(Reconciliation.TOTAL, "220");
    private static final List<Entry> ACTUAL = List.of(TOTAL, amount("E", "40"), amount("S", "180"));

    @Test
    void totalAloneIsNotEnough() {
        assertThat(Reconciliation.compare(RULE, ACTUAL, ACTUAL).state())
                .isEqualTo(RunState.MATCHED);
        var swapped =
                Reconciliation.compare(
                        RULE, ACTUAL, List.of(TOTAL, amount("E", "180"), amount("S", "40")));
        assertThat(swapped.state()).isEqualTo(RunState.MISMATCH);
        assertThat(swapped.counts().totalMatches()).isTrue();
        assertThat(swapped.counts().different()).isEqualTo(2);
        assertThat(swapped.details().get(1).delta()).isEqualTo("-140.00");
        var shifted =
                Reconciliation.compare(
                        RULE, ACTUAL, List.of(TOTAL, amount("E", "180"), amount("N", "40")));
        assertThat(shifted.counts().missingActual()).isOne();
        assertThat(shifted.counts().missingControl()).isOne();
    }

    @Test
    void unknownIsNotZeroAndDuplicatesAreNotAggregated() {
        var zero = List.of(TOTAL, amount("A", "0"), amount("B", "220"));
        var missing = List.of(TOTAL, new Entry("A", null), amount("B", "220"));
        assertThat(Reconciliation.compare(RULE, zero, missing).state())
                .isEqualTo(RunState.REVIEW_REQUIRED);
        assertThatThrownBy(() ->
                        Reconciliation.compare(
                                RULE, zero, List.of(TOTAL, amount("A", "0"), amount("A", "220"))))
                .isInstanceOf(Reconciliation.Incomplete.class)
                .hasMessage("DUPLICATE_KEY");
        assertThatThrownBy(
                        () -> Reconciliation.compare(RULE, zero, List.of(TOTAL, amount("", "220"))))
                .isInstanceOf(Reconciliation.Incomplete.class)
                .hasMessage("INVALID_KEY");
    }

    @Test
    void oneCentAndRoundingAreNotLost() {
        var x = "100000000000000000.01";
        var y = "100000000000000000.02";
        var a = List.of(amount(Reconciliation.TOTAL, x), amount("A", x));
        var b = List.of(amount(Reconciliation.TOTAL, y), amount("A", y));
        assertThat(Reconciliation.compare(RULE, a, b).details().getFirst().delta())
                .isEqualTo("-0.01");
        var rounded =
                List.of(
                        amount(Reconciliation.TOTAL, "1.01"),
                        amount("A", "0.505"),
                        amount("B", "0.505"));
        assertThat(Reconciliation.compare(RULE, rounded, rounded).state())
                .isEqualTo(RunState.REVIEW_REQUIRED);
    }
}
