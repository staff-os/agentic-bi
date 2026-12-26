package io.staffos.goal;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.goal.GoalImport.Day;
import io.staffos.goal.GoalImport.Input;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GoalImportTest {
    private static final YearMonth MONTH = YearMonth.of(2024, 2);
    private static final Set<String> LEAVES = Set.of("001", "1");
    private static final List<Input> TREE =
            List.of(
                    new Input(2, "total", "", "120"),
                    new Input(3, "001", "total", "70.0"),
                    new Input(4, "1", "total", "40.00"));

    @Test
    void preservesCodesAndNormalizesScaleAndOrder() {
        var batch = GoalImport.validate(MONTH, LEAVES, TREE, List.of());
        assertThat(batch.valid()).isTrue();
        assertThat(batch.lines())
                .extracting(GoalImport.GoalLine::orgCode)
                .containsExactly("001", "1", "total");
        assertThat(batch.unallocated().get("total")).isEqualByComparingTo("10");
        assertThat(GoalImport.validate(MONTH, LEAVES, TREE.reversed(), List.of()).digest())
                .isEqualTo(batch.digest());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "-1",
                "+3",
                "0.001",
                "1e4",
                " 2",
                "1,000",
                "=2",
                "1\t",
                "12345678901234567890123"
            })
    void rejectsInexactNumbers(String amount) {
        var batch =
                GoalImport.validate(
                        MONTH, LEAVES, List.of(new Input(2, "1", "", amount)), List.of());
        assertThat(batch.errors())
                .extracting(GoalImport.GoalIssue::code)
                .contains("INVALID_AMOUNT");
        assertThat(batch.lines()).isEmpty();
    }

    @Test
    void rejectsMissingOverlappingAndOverAllocatedCoverage() {
        for (var rows :
                List.of(
                        TREE.subList(0, 2),
                        TREE.subList(1, 3),
                        List.of(TREE.get(0), TREE.get(1), TREE.get(1)),
                        List.of(new Input(2, "total", "", "1"), TREE.get(1), TREE.get(2)),
                        List.of(new Input(2, "001", "1", "2"), new Input(3, "1", "001", "1")),
                        List.of(new Input(2, "4", "", "1")))) {
            assertThat(GoalImport.validate(MONTH, LEAVES, rows, List.of()).valid()).isFalse();
        }
    }

    @Test
    void requiresFullMonotonicCurveWithMatchingMonthEnd() {
        var days =
                IntStream.rangeClosed(1, 29)
                        .mapToObj(i ->
                                new Day(
                                        i + 1,
                                        "001",
                                        MONTH.atDay(i).toString(),
                                        i == 29 ? "70" : Integer.toString(i)))
                        .toList();
        assertThat(GoalImport.validate(MONTH, LEAVES, TREE, days).valid()).isTrue();
        assertThat(GoalImport.validate(MONTH, LEAVES, TREE, days.subList(1, 29)).valid()).isFalse();
        for (int i : List.of(7, 29)) {
            var broken = new java.util.ArrayList<>(days);
            broken.set(
                    i - 1, new Day(i + 1, "001", MONTH.atDay(i).toString(), i == 7 ? "2" : "65"));
            assertThat(GoalImport.validate(MONTH, LEAVES, TREE, broken).valid()).isFalse();
        }
    }
}
