package io.staffos.agent;

import io.staffos.agent.plan.TaskNode;
import io.staffos.review.AnalysisReport;
import io.staffos.review.ReviewResult;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Outcome of running a scenario skill without a conversation (scheduled reports).
 *
 * @param planId plan id
 * @param nodes final node states
 * @param report the report, if the plan got that far
 * @param review the independent review of the report
 */
public record SkillRun(
        String planId,
        List<TaskNode> nodes,
        @Nullable AnalysisReport report,
        @Nullable ReviewResult review) {
    public SkillRun {
        nodes = io.staffos.common.Copies.list(nodes);
    }
}
