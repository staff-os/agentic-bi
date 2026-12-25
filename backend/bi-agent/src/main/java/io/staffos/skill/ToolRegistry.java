package io.staffos.skill;

import java.util.Collection;
import java.util.Optional;

/** Tools available to skills and to the agent. */
public interface ToolRegistry {
    Optional<ToolDefinition> tool(String name);

    Collection<ToolDefinition> tools();
}
