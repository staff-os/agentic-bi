package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.OperationContext;
import io.staffos.common.OperationContext.Outcome;
import io.staffos.common.OperationContext.Stage;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.result.QueryQuality;
import io.staffos.query.time.HolidayCalendar;
import io.staffos.review.ReviewResult;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class OperationStagesTest implements OperationContext.Listener {
    private final Set<Stage> complete = ConcurrentHashMap.newKeySet();
    private final Set<Outcome> outcomes = ConcurrentHashMap.newKeySet();
    private final Set<Long> nodeThreads = ConcurrentHashMap.newKeySet();

    public String id() {
        return "diagnostic";
    }

    public void started(Stage stage) {
        assertThat(OperationContext.current()).isSameAs(this);
        if (stage == Stage.NODE) {
            nodeThreads.add(Thread.currentThread().threadId());
        }
    }

    public void finished(Stage stage, long nanos, String result) {
        if ("ok".equals(result)) {
            complete.add(stage);
        }
    }

    public void outcome(Outcome outcome) {
        outcomes.add(outcome);
    }

    @Test
    void parallelPlanReportsItsOwnStagesAfterRequestBindingEnds() throws Exception {
        var f = new AgentFixture();
        var scope = DemoModel.steward("alice");
        var sid = f.agent.createSession(scope, "analysis").id();
        var queue = new java.util.ArrayDeque<Runnable>();
        try (var binding = OperationContext.bind(this);
                var pending =
                        f.agent.reserveAsk(sid, "为什么上周华东GMV下滑了", scope, AgentService.Ask.PLAIN)) {
            pending.submit(queue::add);
        }
        try (var worker = Executors.newSingleThreadExecutor()) {
            worker.submit(queue.remove()).get(45, TimeUnit.SECONDS);
            assertThat(worker.submit(OperationContext::current).get()).isNull();
        }
        assertThat(complete)
                .contains(
                        Stage.PLAN,
                        Stage.NODE,
                        Stage.COMPILE,
                        Stage.EXECUTE,
                        Stage.REVIEW,
                        Stage.QUALITY,
                        Stage.CONNECT);
        assertThat(nodeThreads).hasSizeGreaterThan(1);
        assertThat(outcomes)
                .contains(Outcome.REPORT, Outcome.CACHE_MISS)
                .doesNotContain(Outcome.QUALITY_HELD, Outcome.REVIEW_BLOCKED);
    }

    @Test
    void evidenceFailureDoesNotCountAsAnApprovedReport() {
        try (var binding = OperationContext.bind(this)) {
            PlanRunner.recordOutcome(
                    null,
                    new ReviewResult(
                            ReviewResult.Verdict.INSUFFICIENT_EVIDENCE,
                            ReviewResult.Credibility.LOW,
                            List.of(),
                            0));
        }
        assertThat(outcomes).containsExactly(Outcome.REVIEW_BLOCKED);
    }

    @Test
    void aHeldAutomaticReportIsNotARegularAnswer() {
        var hold =
                QueryQuality.summary(
                                QueryQuality.Outcome.FAIL, QueryQuality.Coverage.FULL, List.of())
                        .hold("REQUIRED_STEP_HELD");
        var f = new AgentFixture(null, HolidayCalendar.NONE, (scope, targets, version) -> hold);
        var scope = DemoModel.steward("alice");
        var sid = f.agent.createSession(scope, "hold").id();
        try (var binding = OperationContext.bind(this)) {
            f.agent.ask(sid, "为什么上周华东GMV下滑了", scope);
        }
        assertThat(outcomes)
                .contains(Outcome.QUALITY_HELD)
                .doesNotContain(Outcome.REPORT, Outcome.DATA);
    }
}
