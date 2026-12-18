package io.staffos.agent.tool;

import io.staffos.common.Scope;
import io.staffos.query.protocol.FilterNode;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One invocation of a tool by a plan node.
 *
 * @param nodeId calling node; also the evidence id
 * @param params tool arguments
 * @param scope the user the plan runs for
 * @param filters filters from the question, applied to every query in the plan
 * @param upstream outputs of nodes that finished before this one
 */
public record ToolCall(
    String nodeId,
    Map<String, Object> params,
    Scope scope,
    @Nullable FilterNode filters,
    Map<String, ToolOutput> upstream) {
  public ToolCall {
    params = io.staffos.common.Copies.map(params);
    upstream = io.staffos.common.Copies.map(upstream);
  }

  public String param(String name, String fallback) {
    Object v = params.get(name);
    return v == null ? fallback : String.valueOf(v);
  }

  public String required(String name) {
    Object v = params.get(name);
    if (v == null) {
      throw new io.staffos.common.BiException(
          io.staffos.common.ErrorCode.INVALID_QUERY, "Tool parameter " + name + " is required");
    }
    return String.valueOf(v);
  }
}
