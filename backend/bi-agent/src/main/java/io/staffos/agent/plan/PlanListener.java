package io.staffos.agent.plan;

import io.staffos.agent.tool.ToolOutput;
import java.util.List;

/** Receives node state changes as a plan runs. */
public interface PlanListener {
    void started(TaskNode node);

    void done(TaskNode node, ToolOutput output);

    void failed(TaskNode node, String error);

    void abandoned(List<String> nodeIds, String why);
}
