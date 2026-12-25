package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.AttributionCases.Effect;
import io.staffos.agent.plan.TaskNode;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.review.AnalysisReport;
import io.staffos.review.Evidence;
import io.staffos.review.ReviewResult;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/** 逐层归因：在已知位置植入变化，核对每层定位、停止条件和审查。 */
@Execution(ExecutionMode.SAME_THREAD)
class LayeredDrillTest {
    private static final String WHY = "为什么上周GMV下滑了";
    private final Scope steward = DemoModel.steward("alice");

    private record Run(
            List<TaskNode> nodes, @Nullable AnalysisReport report, @Nullable ReviewResult review) {
        TaskNode path() {
            return nodes.stream().filter(n -> n.step().equals("path")).findFirst().orElseThrow();
        }

        String conclusion() {
            return Objects.requireNonNull(report).conclusion();
        }
    }

    private Run run(List<Effect> effects, String question) {
        AgentFixture f = AttributionGraphTest.fixture(effects, List.of());
        String sid = f.agent.createSession(steward, "归因").id();
        f.agent.ask(sid, question, steward);
        String plan = null;
        AnalysisReport report = null;
        ReviewResult review = null;
        for (var e : f.events.after(sid, 0)) {
            if (e.payload().get("planId") instanceof String id) {
                plan = id;
            }
            if (e.payload().get("report") instanceof AnalysisReport r) {
                report = r;
            }
            if (e.payload().get("review") instanceof ReviewResult r) {
                review = r;
            }
        }
        return new Run(f.agent.plan(Objects.requireNonNull(plan), steward).nodes(), report, review);
    }

    @Test
    void theChangeIsFollowedThroughThreeLayers() {
        Run r = run(List.of(new Effect("province = '江苏' AND channel = '直播'", 0.05, 0.05)), WHY);
        assertThat(r.conclusion()).contains("逐层定位到「").contains("江苏").contains("直播").contains("华东");
        Evidence layers =
                Objects.requireNonNull(r.report()).evidence().stream()
                        .filter(e -> e.id().equals("path:gmv"))
                        .findFirst()
                        .orElseThrow();
        assertThat(layers.rows()).hasSize(3);
        // 每层都是上一层的一部分，变化量不会比上一层更集中于别处。
        assertThat(layers.rows())
                .allSatisfy(row ->
                        assertThat((Double) row.get("contribution")).isGreaterThanOrEqualTo(0.5));
        assertThat(layers.period()).isNotNull();
        assertThat(Objects.requireNonNull(r.review()).passed()).isTrue();
    }

    @Test
    void anEvenDropStopsAtTheFirstLayer() {
        Run r = run(List.of(new Effect("1 = 1", 0.5, 0.5)), WHY);
        assertThat(r.path().summary()).startsWith("没有继续拆解：").contains("没有明显集中");
        assertThat(r.conclusion()).doesNotContain("逐层定位");
        assertThat(Objects.requireNonNull(r.review()).passed()).isTrue();
    }

    @Test
    void ratiosAreNotFollowedBecauseTheirSharesDoNotAddUp() {
        Run r = run(List.of(new Effect("channel = '搜索'", 1, 2)), "为什么上周支付转化率下降了");
        assertThat(r.nodes()).extracting(TaskNode::step).doesNotContain("path");
    }
}
