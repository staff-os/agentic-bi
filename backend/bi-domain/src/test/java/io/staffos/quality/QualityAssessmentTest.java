package io.staffos.quality;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Scope;
import io.staffos.quality.QualityAssessment.Evidence;
import io.staffos.query.result.QualityLookup.Target;
import io.staffos.query.result.QueryQuality;
import io.staffos.query.result.QueryQuality.Coverage;
import io.staffos.query.result.QueryQuality.Outcome;
import io.staffos.query.time.ResolvedTime.Days;
import io.staffos.query.time.ResolvedTime.Period;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class QualityAssessmentTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Scope SAM = new Scope("t", "w", "sam", Set.of(), Map.of(), 2);
    private static final LocalDate DAY = LocalDate.of(2026, 3, 20);
    private static final Target MONTH =
            target("a", new Period(DAY.withDayOfMonth(1), DAY.withDayOfMonth(31)));

    private static Target target(String ds, Period... periods) {
        return new Target(ds, "s", "rev", true, ZONE.getId(), List.of(periods));
    }

    private static Evidence day(String ds, LocalDate date, Outcome outcome) {
        return new Evidence(ds, "rev", date, false, outcome, "COMPLETED", true, 1);
    }

    private static QueryQuality assess(List<Target> targets, Evidence... runs) {
        return new QualityAssessment(
                        (tenant, keys, source, cutoff) -> {
                            assertThat(tenant).isEqualTo("t");
                            assertThat(keys)
                                    .containsExactlyElementsOf(
                                            targets.stream().map(Target::dataset).toList());
                            return List.of(runs);
                        },
                        Clock.systemUTC(),
                        ZONE)
                .assess(SAM, targets, "v1");
    }

    @Test
    void aDayIsNotAMonth() {
        QueryQuality q =
                assess(
                        List.of(MONTH),
                        day("a", DAY, Outcome.PASS),
                        day("a", DAY.minusMonths(1), Outcome.FAIL));
        assertThat(q.outcome()).isEqualTo(Outcome.PASS);
        assertThat(q.coverage()).isEqualTo(Coverage.PARTIAL);
        assertThat(q.reasons()).containsExactly("PARTIAL_PERIOD");
        assertThat(q.checkedDays()).isEqualTo(1);
        assertThat(q.requestedDays()).isEqualTo(31);
        assertThat(q.lastCheckedDay()).isEqualTo(DAY);
    }

    @Test
    void comparisonsAndWorkdaysDoNotDoubleCount() {
        Target t =
                target(
                        "a",
                        new Period(DAY, DAY.plusDays(1)),
                        new Period(
                                DAY.minusDays(3),
                                DAY,
                                new Days("workday", List.of(DAY.minusDays(3), DAY))));
        QueryQuality actual =
                assess(
                        List.of(t),
                        day("a", DAY.minusDays(1), Outcome.FAIL),
                        day("a", DAY.minusDays(3), Outcome.PASS),
                        day("a", DAY, Outcome.PASS),
                        day("a", DAY.plusDays(1), Outcome.PASS));
        assertThat(actual.requestedDays()).isEqualTo(3);
        assertThat(actual.checkedDays()).isEqualTo(3);
        assertThat(actual.coverage()).isEqualTo(Coverage.FULL);
        assertThat(actual.outcome()).isEqualTo(Outcome.PASS);
    }

    @Test
    void unknownCannotHideAFailureInAnotherDataset() {
        QueryQuality q =
                assess(
                        List.of(MONTH, target("b", new Period(DAY, DAY))),
                        day("a", DAY, Outcome.FAIL),
                        day("b", DAY, Outcome.UNKNOWN));
        assertThat(q.outcome()).isEqualTo(Outcome.FAIL);
        assertThat(q.checkedDays()).isNull();
        assertThat(q.coverage()).isEqualTo(Coverage.PARTIAL);
    }

    @Test
    void noRuleIsDistinctFromNoValidEvidence() {
        assertThat(assess(List.of(MONTH)).outcome()).isEqualTo(Outcome.UNCHECKED);
        for (Evidence run :
                List.of(
                        new Evidence("a", null, null, false, Outcome.UNKNOWN, null, false, 1),
                        new Evidence("a", "old", DAY, false, Outcome.FAIL, "COMPLETED", true, 1),
                        new Evidence("a", "rev", DAY, false, Outcome.PASS, "COMPLETED", false, 1),
                        new Evidence("a", "rev", DAY, false, Outcome.FAIL, "CHECK_ERROR", true, 1),
                        day("a", DAY.minusMonths(1), Outcome.FAIL))) {
            QueryQuality q = assess(List.of(MONTH), run);
            assertThat(q.outcome()).isEqualTo(Outcome.UNKNOWN);
            assertThat(q.coverage()).isEqualTo(Coverage.NONE);
        }
    }

    @Test
    void changedSourcesAndOtherTimeColumnsCannotReuseEvidence() {
        Evidence good = day("a", DAY, Outcome.PASS);
        for (Target t :
                List.of(
                        new Target("a", "s", "rev", false, ZONE.getId(), MONTH.periods()),
                        new Target("a", "s", "rev", true, "UTC", MONTH.periods()))) {
            assertThat(assess(List.of(t), good).coverage()).isEqualTo(Coverage.UNKNOWN);
        }
        var service =
                new QualityAssessment(
                        (tenant, keys, source, cutoff) -> List.of(good), Clock.systemUTC(), ZONE);
        assertThat(service.assess(SAM, List.of(MONTH), "v2").outcome()).isEqualTo(Outcome.UNKNOWN);
    }
}
