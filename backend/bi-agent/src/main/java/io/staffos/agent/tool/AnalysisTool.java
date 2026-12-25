package io.staffos.agent.tool;

/** Implementation of a built-in tool. */
public interface AnalysisTool {
    String name();

    ToolOutput run(ToolCall call);
}
