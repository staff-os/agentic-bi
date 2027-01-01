package io.staffos.app.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.query.QueryRows;
import io.staffos.query.QueryRowsFixture;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.result.QueryResult;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GoalActualsTest {
    private static final List<String> MEMBERS = List.of("01", "1");

    private static QueryRows rows(List<Map<String, Object>> rows, boolean truncated) {
        var columns =
                List.of(
                        new OutputColumn(
                                "org", "dimension", "dimension:org", "组织", null, null, null, null),
                        new OutputColumn(
                                "cash",
                                "metric",
                                "metric:cash",
                                "金额",
                                "cash@v1",
                                "元",
                                "number",
                                null));
        return QueryRowsFixture.page(
                new QueryResult(
                        "ok",
                        columns,
                        rows,
                        null,
                        rows.size(),
                        truncated,
                        "",
                        null,
                        List.of(),
                        false,
                        "",
                        List.of(),
                        null,
                        null));
    }

    @Test
    void aggregateBeforeRoundingAndDoNotCollapseLeadingZero() {
        var sample =
                rows(
                        List.of(
                                Map.of("org", "01", "cash", new BigDecimal("0.004")),
                                Map.of("org", "1", "cash", new BigDecimal("0.004"))),
                        false);
        var facts = GoalActuals.amount(sample, MEMBERS, List.of());
        assertThat(facts.complete()).isTrue();
        assertThat(facts.amount()).isEqualByComparingTo("0.008");
    }

    @Test
    void neverExposePartialSums() {
        Map<String, Object> a = Map.of("org", "1", "cash", 1L);
        for (var sample :
                List.of(
                        rows(List.of(a), false),
                        rows(List.of(a, a), false),
                        rows(List.of(a), true),
                        rows(List.of(a, Map.of("org", "02", "cash", 2)), false),
                        rows(List.of(a, Map.of("org", "01", "cash", 2.5)), false))) {
            var result = GoalActuals.amount(sample, MEMBERS, List.of());
            assertThat(result.complete()).isFalse();
            assertThat(result.amount()).isNull();
        }
        var empty = GoalActuals.amount(rows(List.of(), false), MEMBERS, List.of());
        assertThat(empty.amount()).isNull();
        assertThat(empty.complete()).isTrue();
    }

    @Test
    void clampOnlyImplicitDate() {
        var today = LocalDate.of(2026, 12, 15);
        var month = YearMonth.from(today);
        assertThat(GoalProgressService.through(month.plusMonths(1), today, null)).isNull();
        assertThat(GoalProgressService.through(month.minusMonths(1), today, null))
                .isEqualTo("2026-11-30");
        assertThat(GoalProgressService.through(month, today, null)).isEqualTo(today);
        assertThat(GoalProgressService.through(month, today, today.minusDays(1)))
                .isEqualTo(today.minusDays(1));
        assertThatThrownBy(() -> GoalProgressService.through(month, today, today.plusDays(1)))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> GoalProgressService.through(month, today, today.minusMonths(1)))
                .isInstanceOf(BiException.class);
    }
}
