package io.staffos.agent;

import io.staffos.agent.plan.NodeStatus;
import io.staffos.agent.plan.TaskGraph;
import io.staffos.agent.plan.TaskNode;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Changes the user makes to a proposed plan before confirming it.
 *
 * @param addDimensions dimensions to drill into as well
 * @param removeNodes nodes to drop
 */
public record PlanEdits(List<String> addDimensions, List<String> removeNodes) {
    public static final PlanEdits NONE = new PlanEdits(List.of(), List.of());

    public PlanEdits {
        addDimensions = io.staffos.common.Copies.list(addDimensions);
        removeNodes = io.staffos.common.Copies.list(removeNodes);
    }

    TaskGraph apply(String planId, TaskGraph graph, SemanticModel model) {
        TaskGraph g = new TaskGraph(planId, graph.skill(), graph.nodes());
        for (String nodeId : removeNodes()) {
            g.remove(nodeId);
        }
        for (String dim : addDimensions()) {
            TaskNode template =
                    g.nodes().stream()
                            .filter(n -> "dimension_drilldown".equals(n.tool()))
                            .findFirst()
                            .orElseThrow(() ->
                                    new BiException(
                                            ErrorCode.INVALID_QUERY,
                                            "This plan has no drill-down step"));
            String label = model.dimension(dim).map(Dimension::name).orElse(dim);
            Map<String, Object> params = new LinkedHashMap<>(template.params());
            params.put("dimension", dim);
            TaskNode node =
                    new TaskNode(
                            template.step() + ":" + dim,
                            template.step(),
                            "按 " + label + " 拆解变化",
                            template.tool(),
                            params,
                            template.dependsOn(),
                            NodeStatus.TODO,
                            null,
                            null);
            g.add(node, template.id());
        }
        return g;
    }
}
