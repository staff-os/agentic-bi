package io.staffos.agent.nlq;

import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.SemanticQuery.OrderBy;
import io.staffos.query.protocol.TimeSpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
    metrics = io.staffos.common.Copies.list(metrics);
    dimensions = io.staffos.common.Copies.list(dimensions);
    filters = io.staffos.common.Copies.map(filters);
    understood = io.staffos.common.Copies.list(understood);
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

  /** The same frame with another description. */
  public QuestionFrame withUnderstood(List<String> text) {
    return new QuestionFrame(
        metrics, dimensions, filters, range, n, grain, compare, top, ascending, text);
  }

  /** The frame as plain values, stored on answer events as the next turn's context. */
  public Map<String, Object> toMap() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("metrics", metrics);
    m.put("dimensions", dimensions);
    m.put("filters", filters);
    if (range != null) {
      m.put("range", range);
    }
    if (n != null) {
      m.put("n", n);
    }
    if (grain != null) {
      m.put("grain", grain);
    }
    if (compare != null) {
      m.put("compare", compare);
    }
    if (top != null) {
      m.put("top", top);
    }
    m.put("ascending", ascending);
    return m;
  }

  /** Reads {@link #toMap()} back, as stored or as parsed from JSON; null when it is not a frame. */
  public static @Nullable QuestionFrame fromMap(@Nullable Object raw) {
    if (!(raw instanceof Map<?, ?> m) || !(m.get("metrics") instanceof List<?> ms)) {
      return null;
    }
    Map<String, List<String>> filters = new LinkedHashMap<>();
    if (m.get("filters") instanceof Map<?, ?> f) {
      f.forEach((k, v) -> filters.put(String.valueOf(k), strings(v)));
    }
    return new QuestionFrame(
        strings(ms),
        strings(m.get("dimensions")),
        filters,
        m.get("range") instanceof String r ? r : null,
        m.get("n") instanceof Number x ? Integer.valueOf(x.intValue()) : null,
        m.get("grain") instanceof String g ? g : null,
        m.get("compare") instanceof String c ? c : null,
        m.get("top") instanceof Number t ? Integer.valueOf(t.intValue()) : null,
        Boolean.TRUE.equals(m.get("ascending")),
        List.of());
  }

  private static List<String> strings(@Nullable Object v) {
    List<String> out = new ArrayList<>();
    if (v instanceof List<?> l) {
      l.forEach(x -> out.add(String.valueOf(x)));
    }
    return out;
  }

  /** What a written query asks for: equality filters, relative time, ordering by a metric. */
  public static QuestionFrame fromQuery(SemanticQuery q, List<String> understood) {
    Map<String, List<String>> filters = new LinkedHashMap<>();
    FilterNode node = q.filters();
    if (node != null && node.or() == null) {
      for (FilterNode leaf : node.leaves()) {
        String field = leaf.field();
        if (field != null && ("eq".equals(leaf.op()) || "in".equals(leaf.op()))) {
          filters.put(
              field,
              strings(
                  leaf.value() instanceof List<?>
                      ? leaf.value()
                      : List.of(String.valueOf(leaf.value()))));
        }
      }
    }
    TimeSpec t = q.time();
    TimeSpec.TimeRange r = t == null ? null : t.range();
    List<OrderBy> order = q.orderBy();
    boolean byMetric =
        !order.isEmpty()
            && q.metrics().stream().anyMatch(x -> x.metric().equals(order.get(0).field()));
    return new QuestionFrame(
        q.metrics().stream().map(MetricRef::metric).toList(),
        q.dimensions().stream().map(DimensionRef::dimension).toList(),
        filters,
        r == null ? null : r.relative(),
        r == null ? null : r.n(),
        t == null ? null : t.grain(),
        t == null || t.compare().isEmpty() ? null : t.compare().get(0),
        byMetric ? q.limit() : null,
        byMetric && !order.get(0).desc(),
        understood);
  }
}
