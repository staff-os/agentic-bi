package io.staffos.agent.plan;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A node of a task graph (immutable snapshot; the graph replaces nodes as they change).
 *
 * @param id node id, e.g. {@code drill:channel}
 * @param step skill step id the node came from
 * @param title shown to the user
 * @param tool tool to call
 * @param params tool arguments
 * @param dependsOn ids of nodes that must be done first
 * @param status state
 * @param summary one-line outcome when done
 * @param error why it failed
 */
public record TaskNode(
        String id,
        String step,
        String title,
        String tool,
        Map<String, Object> params,
        List<String> dependsOn,
        NodeStatus status,
        @Nullable String summary,
        @Nullable String error) {
    public TaskNode {
        params = io.staffos.common.Copies.map(params);
        dependsOn = io.staffos.common.Copies.list(dependsOn);
    }

    TaskNode with(NodeStatus s, @Nullable String summary, @Nullable String error) {
        return new TaskNode(id, step, title, tool, params, dependsOn, s, summary, error);
    }
}
