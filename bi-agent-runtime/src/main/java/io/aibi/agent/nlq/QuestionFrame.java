package io.aibi.agent.nlq;

import io.aibi.query.protocol.FilterNode;
import io.aibi.query.protocol.SemanticQuery;
import io.aibi.query.protocol.SemanticQuery.DimensionRef;
import io.aibi.query.protocol.SemanticQuery.MetricRef;
import io.aibi.query.protocol.SemanticQuery.OrderBy;
import io.aibi.query.protocol.TimeSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * What a question asks for, before it becomes a query. The analysis path reuses it for the metric,
 * period, comparison and filters of a plan.
 *
 * @param metrics metric keys
 * @param dimensions group-by dimension keys
 * @param filters dimension key to canonical values
 * @param range relative range name, or null for the engine default
 * @param n count for {@code last_n_*} ranges
 * @param grain time grain for trends
 * @param compare wow, mom, yoy or dod
 * @param top row limit for rankings
 * @param ascending ranking direction
 * @param understood what was recognized, shown to the user
 */
public record QuestionFrame(
    List<String> metrics,
    List<String> dimensions,
    Map<String, List<String>> filters,
    @Nullable String range,
    @Nullable Integer n,
    @Nullable String grain,
    @Nullable String compare,
    @Nullable Integer top,
    boolean ascending,
    List<String> understood) {

  public QuestionFrame {
    metrics = io.aibi.common.Copies.list(metrics);
    dimensions = io.aibi.common.Copies.list(dimensions);
    filters = io.aibi.common.Copies.map(filters);
    understood = io.aibi.common.Copies.list(understood);
  }

  /** The filters as an sq/1 filter tree, or null. */
  public @Nullable FilterNode filterNode() {
    List<FilterNode> leaves = new ArrayList<>();
    filters.forEach((dim, values) ->
        leaves.add(
            values.size() == 1
                ? FilterNode.leaf(dim, "eq", values.get(0))
                : FilterNode.leaf(dim, "in", values)));
    if (leaves.isEmpty()) {
      return null;
    }
    return leaves.size() == 1 ? leaves.get(0) : FilterNode.and(leaves);
  }

  /** Builds the sq/1 query. */
  public SemanticQuery toQuery() {
    TimeSpec time =
        range == null && grain == null && compare == null
            ? null
            : new TimeSpec(
                null,
                grain,
                range == null ? null : TimeSpec.TimeRange.relative(range, n),
                compare == null ? List.of() : List.of(compare),
                null,
                null);
    List<OrderBy> order = new ArrayList<>();
    if (top != null) {
      order.add(new OrderBy(metrics.get(0), !ascending));
    }
    return new SemanticQuery(
        SemanticQuery.VERSION,
        null,
        metrics.stream().map(MetricRef::of).toList(),
        List.of(),
        dimensions.stream().map(DimensionRef::of).toList(),
        filterNode(),
        null,
        time,
        order,
        top,
        null);
  }
}
