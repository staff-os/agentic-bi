package io.staffos.app.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.staffos.agent.nlq.QuestionCheck;
import io.staffos.agent.nlq.QuestionCheck.Aspect;
import io.staffos.agent.nlq.QuestionCheck.Status;
import io.staffos.app.intelligence.BusinessQuery.Measure;
import io.staffos.app.intelligence.BusinessQuery.Plan;
import io.staffos.app.intelligence.BusinessQuery.Selection;
import io.staffos.common.BiException;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.QueryParser;
import io.staffos.semantic.model.OntologyAsset.Kind;
import io.staffos.semantic.model.OntologyAsset.Ref;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class BusinessPlanCheckTest {
    @Test
    void detectsChangedPlanBeforeExecutionAndKeepsUnspecifiedTimeRoleUnknown() {
        var day = LocalDate.of(2026, 12, 15);
        var model = DemoModel.load(day);
        var measure = new Measure(new Ref(Kind.OBJECT, "obj", 1), "gmv");
        var expected =
                new Selection(
                        "session",
                        List.of(),
                        List.of(measure),
                        "area",
                        null,
                        null,
                        null,
                        null,
                        day,
                        day);
        var wrong =
                new QueryParser()
                        .parse(
                                """
                                {"version":"semq/v1","metrics":["order_cnt"],"time":{"range":"last_month"}}
                                """);
        var planned = new Plan(model, wrong, List.of(), List.of(), "", "");
        var report = BusinessPlanCheck.inspect(model, expected, planned);
        assertThat(report)
                .containsEntry(Aspect.GROUP, Status.CONFLICT)
                .containsEntry(Aspect.METRIC, Status.CONFLICT)
                .containsEntry(Aspect.PERIOD, Status.CONFLICT)
                .containsEntry(Aspect.TIME_ROLE, Status.UNCOVERED);
        var meters = new SimpleMeterRegistry();
        try {
            for (var mode : QuestionCheck.Mode.values()) {
                var check = new BusinessPlanCheck(new QuestionCheck(mode, ignored -> {}), meters);
                if (mode == QuestionCheck.Mode.ACTIVE) {
                    assertThatThrownBy(() -> check.verify(model, expected, planned))
                            .isInstanceOf(BiException.class);
                } else {
                    check.verify(model, expected, planned);
                }
            }
            assertThat(meters.getMeters()).hasSize(8);
        } finally {
            meters.close();
        }
    }
}
