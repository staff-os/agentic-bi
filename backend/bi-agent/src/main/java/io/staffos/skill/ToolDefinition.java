package io.staffos.skill;

import java.util.Map;

/**
 * A tool the agent can call. The input schema is JSON Schema, also exposed over MCP and as Spring
 * AI tool callbacks.
 *
 * @param name unique name, e.g. {@code semantic_query}
 * @param description what it does, for the model
 * @param inputSchema JSON Schema of the arguments
 * @param readOnly true when the tool changes nothing
 */
public record ToolDefinition(
        String name, String description, Map<String, Object> inputSchema, boolean readOnly) {
    public ToolDefinition {
        inputSchema = io.staffos.common.Copies.map(inputSchema);
    }
}
