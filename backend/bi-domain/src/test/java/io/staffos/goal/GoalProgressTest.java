package io.staffos.goal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.goal.GoalProgress.Control;
import io.staffos.goal.GoalProgress.Facts;
import io.staffos.goal.GoalProgress.Freshness;
import io.staffos.goal.GoalProgress.Pace;
import io.staffos.goal.GoalProgress.Risk;
import io.staffos.goal.GoalProgress.State;
import io.staffos.query.result.QueryQuality;
import io.staffos.query.result.QueryQuality.Coverage;
import io.staffos.query.result.QueryQuality.Outcome;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GoalProgressTest {
    private static final QueryQuality PASS =
            QueryQuality.summary(Outcome.PASS, Coverage.FULL, java.util.List.of());
    private static final YearMonth MONTH = YearMonth.of(2024, 2);
    private static final LocalDate DAY = MONTH.atDay(17);
    private static final BigDecimal PLAN = new BigDecimal("1200000.00");
    private static final BigDecimal ACTUAL = new BigDecimal("600000.00");

    private static Facts facts(String n) {
        return new Facts(new BigDecimal(n), true, Freshness.READY, PASS, Control.NOT_REQUIRED);
    }

    @Test
    void sameActualDifferentPlans() {
        var raw = facts("600000");
        var original = GoalProgress.calculate(MONTH, DAY, new BigDecimal("1000000"), null, raw);
        var revised = GoalProgress.calculate(MONTH, DAY, PLAN, new BigDecimal("750000"), raw);
        assertThat(original.attainment()).isEqualTo("0.600000");
        assertThat(original.remaining()).isEqualTo("400000.00");
        assertThat(original.pace()).isEqualTo(Pace.NO_CURVE);
        assertThat(original.paceVariance()).isNull();
        assertThat(revised.attainment()).isEqualTo("0.500000");
        assertThat(revised.remaining()).isEqualTo("600000.00");
        assertThat(revised.paceVariance()).isEqualTo("-150000.00");
        assertThat(revised.pace()).isEqualTo(Pace.BEHIND);
        assertThat(revised.automaticAllowed()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "0, 0.000000, 1200000.00, 0.00, BEHIND",
        "-2.005,-0.000002,1200002.01,0.00,BEHIND",
        "1199999.99,1.000000,0.01,0.00,BEHIND",
        "1200000,1.000000,0.00,0.00,ON_TRACK",
        "1800000.005,1.500000,0.00,600000.01,AHEAD"
    })
    void leapMonthAndPrecision(
            String input, String ratio, String remaining, String excess, Pace pace) {
        var r = GoalProgress.calculate(MONTH, MONTH.atEndOfMonth(), PLAN, null, facts(input));
        assertThat(r.attainment()).isEqualTo(ratio);
        assertThat(r.remaining()).isEqualTo(remaining);
        assertThat(r.excess()).isEqualTo(excess);
        assertThat(r.pace()).isEqualTo(pace);
        assertThat(r.plannedToDate()).isEqualTo("1200000.00");
    }

    @Test
    void distinguishMissingFromZero() {
        var absent = GoalProgress.calculate(MONTH, DAY, null, null, facts("10"));
        assertThat(absent.state()).isEqualTo(State.NO_TARGET);
        assertThat(absent.variance()).isNull();
        var zero = GoalProgress.calculate(MONTH, DAY, BigDecimal.ZERO, null, facts("10"));
        assertThat(zero.state()).isEqualTo(State.ZERO_TARGET);
        assertThat(zero.variance()).isEqualTo("10.00");
        assertThat(zero.attainment()).isNull();
        assertThat(zero.pace()).isNull();
        assertThat(zero.automaticAllowed()).isFalse();
        var missing =
                GoalProgress.calculate(
                        MONTH,
                        DAY,
                        PLAN,
                        null,
                        new Facts(null, true, Freshness.UNKNOWN, null, Control.NOT_REQUIRED));
        assertThat(missing.state()).isEqualTo(State.NO_ACTUAL);
        assertThat(missing.actual()).isNull();
        assertThat(GoalProgress.notStarted(PLAN).state()).isEqualTo(State.NOT_STARTED);
        assertThat(GoalProgress.calculate(MONTH, DAY, PLAN, null, Facts.incomplete()).state())
                .isEqualTo(State.INCOMPLETE);
    }

    @Test
    void neverReturnPartialOrHeldConclusions() {
        var partial =
                GoalProgress.calculate(
                        MONTH,
                        DAY,
                        PLAN,
                        null,
                        new Facts(ACTUAL, false, Freshness.READY, PASS, Control.MATCHED));
        assertThat(partial.actual()).isNull();
        assertThat(partial.riskCodes()).contains(Risk.INCOMPLETE_RESULT);
        for (var f :
                new Facts[] {
                    new Facts(ACTUAL, true, Freshness.LATE, PASS, Control.MATCHED),
                    new Facts(
                            ACTUAL,
                            true,
                            Freshness.READY,
                            PASS.hold("failure"),
                            Control.NOT_REQUIRED),
                    new Facts(ACTUAL, true, Freshness.READY, PASS, Control.MISMATCH),
                    new Facts(ACTUAL, true, Freshness.READY, PASS, Control.PENDING)
                }) {
            var r = GoalProgress.calculate(MONTH, DAY, PLAN, null, f);
            assertThat(r.state()).isEqualTo(State.HOLD);
            assertThat(r.actual()).isEqualTo("600000.00");
            assertThat(r.variance()).isNull();
            assertThat(r.pace()).isNull();
            assertThat(r.attainment()).isNull();
            assertThat(r.automaticAllowed()).isFalse();
            assertThat(r.riskCodes()).hasSize(1);
        }
    }

    @Test
    void noticesPreserveArithmeticOnly() {
        var f =
                new Facts(
                        ACTUAL,
                        true,
                        Freshness.UNKNOWN,
                        QueryQuality.summary(Outcome.FAIL, Coverage.PARTIAL, java.util.List.of()),
                        Control.NOT_REQUIRED);
        var r = GoalProgress.calculate(MONTH, DAY, PLAN, ACTUAL, f);
        assertThat(r.state()).isEqualTo(State.OK);
        assertThat(r.riskCodes())
                .containsExactly(
                        Risk.FRESHNESS_UNKNOWN, Risk.QUALITY_INCOMPLETE, Risk.QUALITY_WARNING);
        assertThat(r.pace()).isEqualTo(Pace.REVIEW);
        assertThat(r.automaticAllowed()).isFalse();
        assertThat(r.paceVariance()).isEqualTo("0.00");
    }

    @Test
    void rejectsImpossiblePlans() {
        for (String n : new String[] {"-1", "1.001", "1E+22"}) {
            assertThatThrownBy(() -> GoalProgress.notStarted(new BigDecimal(n)))
                    .isInstanceOf(BiException.class);
        }
        assertThatThrownBy(() ->
                        GoalProgress.calculate(MONTH, DAY.plusMonths(1), PLAN, null, facts("1")))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() ->
                        GoalProgress.calculate(
                                MONTH, DAY, PLAN, PLAN.add(BigDecimal.ONE), facts("1")))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() ->
                        GoalProgress.calculate(
                                MONTH, MONTH.atEndOfMonth(), PLAN, ACTUAL, facts("1")))
                .isInstanceOf(BiException.class);
    }
}
