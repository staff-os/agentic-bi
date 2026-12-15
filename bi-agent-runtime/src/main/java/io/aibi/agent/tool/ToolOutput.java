package io.aibi.agent.tool;

import io.aibi.review.Evidence;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * What a tool produced.
 *
 * @param summary one line for the user and for the plan view
 * @param evidence table the step produced, cited by the report
 * @param data structured results for downstream steps
 * @param halt stop the plan: remaining nodes are abandoned (e.g. no change to explain)
 */
public record ToolOutput(
    String summary, @Nullable Evidence evidence, Map<String, Object> data, boolean halt) {
  public ToolOutput {
    data = io.aibi.common.Copies.map(data);
  }
}
