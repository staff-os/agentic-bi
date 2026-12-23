package io.staffos.agent.tool;

import io.staffos.common.Scope;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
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

  /**
   * The period to analyze: days from {@code start} to {@code end}, or {@code range}, last_week by
   * default, with {@code n} for last_n_* ranges. A rolling range without a valid count is an error;
   * guessing one would analyze another period.
   */
  public TimeRange range() {
    if (params.containsKey("start") || params.containsKey("end")) {
      return dates();
    }
    String name = param("range", "last_week");
    if (!name.startsWith("last_n_")) {
      return TimeRange.relative(name, null);
    }
    if (!(params.get("n") instanceof Number n) || n.intValue() < 1 || n.intValue() > 3660) {
      throw incomplete();
    }
    return TimeRange.relative(name, n.intValue());
  }

  private TimeRange dates() {
    try {
      LocalDate start = LocalDate.parse(param("start", ""));
      LocalDate end = LocalDate.parse(param("end", ""));
      if (!end.isBefore(start)) {
        return TimeRange.absolute(start, end);
      }
    } catch (DateTimeParseException e) {
      // 与起止颠倒一样，不猜测原本要统计哪一段。
    }
    throw incomplete();
  }

  private static io.staffos.common.BiException incomplete() {
    return new io.staffos.common.BiException(
        io.staffos.common.ErrorCode.INVALID_QUERY, "计划的时间范围不完整，请重新提问生成分析");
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
