package io.staffos.app.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.app.intelligence.GoalDirectory.VisibleGoal;
import io.staffos.app.intelligence.GoalProgressService.GoalSelector;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GoalQuestionTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 15);
    private static final VisibleGoal SALES =
            new VisibleGoal(
                    "s",
                    "2026-11",
                    "gmv",
                    "GMV",
                    List.of("成交金额"),
                    "area",
                    "大区",
                    List.of("华东", "华南"));

    @Test
    void compareInNaturalLanguage() {
        var r = GoalQuestion.select("上月华东成交金额按原计划和最新计划分别还差多少钱？", TODAY, List.of(SALES));
        assertThat(r).isNotNull();
        assertThat(r.selectors())
                .extracting(GoalSelector::type)
                .containsExactly("ORIGINAL", "CURRENT");
        assertThat(r.orgId()).isEqualTo("华东");
        assertThat(GoalQuestion.select("2026年11月华东GMV目标达成率", TODAY, List.of(SALES))).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "华东GMV目标",
                "上月华东和华南GMV目标",
                "上月华东GMV目标和利润",
                "上月华东GMV目标达成率并列出合同",
                "本月华东GMV达成率",
                "上月截至昨天华东GMV目标",
                "上月华北GMV目标",
                "上月华东GMV目标，排除退款"
            })
    void rejectMissingOrUnusedParts(String q) {
        assertThat(GoalQuestion.select(q, TODAY, List.of(SALES))).isNull();
    }

    @Test
    void shorthandMustMatchOnlyOnePublishedGoal() {
        var cash =
                new VisibleGoal(
                        "a", "2026-11", "paid", "回款金额", List.of(), "area", "大区", List.of("华东"));
        var other =
                new VisibleGoal(
                        "b", "2026-11", "net", "回款总额", List.of(), "area", "大区", List.of("华东"));
        var q = "华东上个月回款离目标还差多少";
        assertThat(GoalQuestion.select(q, TODAY, List.of(cash))).isNotNull();
        assertThat(GoalQuestion.select(q, TODAY, List.of(cash, other))).isNull();
    }
}
