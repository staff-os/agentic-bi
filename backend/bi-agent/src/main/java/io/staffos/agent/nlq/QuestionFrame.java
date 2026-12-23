package io.staffos.agent.nlq;

import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.Derived;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.SemanticQuery.OrderBy;
import io.staffos.query.protocol.TimeSpec;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * What a question asks for, before it becomes a query. The analysis path reuses it for the metric,
 * period, comparison and filters of a plan.
 *
 * @param metrics metric keys
 * @param dimensions group-by dimension keys
 * @param filters dimension key to canonical values
 * @param excluded dimension key to canonical values left out
 * @param thresholds limits on the size of metrics
 * @param dates calendar days; set instead of {@code range}
 * @param range relative range name, or null for the engine default
 * @param n count for {@code last_n_*} ranges
 * @param grain time grain for trends
 * @param compare wow, mom, yoy or dod
 * @param calc {@link #SHARE} or {@link #DAILY}, calculated from every metric; null for plain
 *     figures
 * @param top row limit for rankings
 * @param ascending ranking direction
 * @param understood what was recognized, shown to the user
 * @param extra requirements beyond the plain conditions: 或者, limits on single records, 比值, 连续变化,
 *     ranking by change and details
 */
public record QuestionFrame(
    List<String> metrics,
    List<String> dimensions,
    Map<String, List<String>> filters,
    Map<String, List<String>> excluded,
    List<Threshold> thresholds,
    @Nullable Dates dates,
    @Nullable String range,
    @Nullable Integer n,
    @Nullable String grain,
    @Nullable String compare,
    @Nullable String calc,
    @Nullable Integer top,
    boolean ascending,
    List<String> understood,
    Extra extra) {

  /** Each group's part of the total. */
  static final String SHARE = "share";

  /** The average per calendar day. */
  static final String DAILY = "daily";

  public QuestionFrame {
    metrics = io.staffos.common.Copies.list(metrics);
    dimensions = io.staffos.common.Copies.list(dimensions);
    filters = io.staffos.common.Copies.map(filters);
    excluded = io.staffos.common.Copies.map(excluded);
    // 去掉对比或占比后，针对它们的数值条件也不再成立。
    thresholds =
        thresholds.stream()
            .filter(t -> compare != null || !t.ofChange())
            .filter(t -> t.fits(calc))
            .toList();
    understood = io.staffos.common.Copies.list(understood);
    // 去掉它们依赖的条件后，这些要求也不再成立。
    extra =
        new Extra(
            extra.either() && filters.size() == 2,
            extra.rows(),
            extra.ratio() && metrics.size() == 2,
            metrics.size() == 1 && !dimensions.isEmpty() ? extra.streak() : null,
            compare != null && !dimensions.isEmpty() ? extra.ranked() : null,
            extra.detail());
  }

  /** Every dimension the figures are limited by. */
  public Set<String> filtered() {
    Set<String> out = new LinkedHashSet<>(filters.keySet());
    out.addAll(excluded.keySet());
    return out;
  }

  /**
   * The same frame for other metrics, groups and filters. Limits on metrics that are gone, or with
   * nothing left to list, go too.
   */
  QuestionFrame with(
      List<String> metrics,
      List<String> dimensions,
      Map<String, List<String>> filters,
      Map<String, List<String>> excluded) {
    return new QuestionFrame(
        metrics,
        dimensions,
        filters,
        excluded,
        dimensions.isEmpty() && grain == null
            ? List.of()
            : thresholds.stream().filter(t -> metrics.contains(t.metric())).toList(),
        dates,
        range,
        n,
        grain,
        compare,
        calc,
        top,
        ascending,
        List.of(),
        extra);
  }

  /** The same frame with another comparison, or none. */
  QuestionFrame compared(@Nullable String compare) {
    return new QuestionFrame(
        metrics,
        dimensions,
        filters,
        excluded,
        thresholds,
        dates,
        range,
        n,
        grain,
        compare,
        calc,
        top,
        ascending,
        List.of(),
        extra);
  }

  /** The same frame with another calculation, or none. */
  QuestionFrame calculated(@Nullable String calc) {
    return new QuestionFrame(
        metrics,
        dimensions,
        filters,
        excluded,
        thresholds,
        dates,
        range,
        n,
        grain,
        compare,
        calc,
        top,
        ascending,
        List.of(),
        extra);
  }

  /** The same frame with another time grain, or none. */
  QuestionFrame grained(@Nullable String grain) {
    return new QuestionFrame(
        metrics,
        dimensions,
        filters,
        excluded,
        thresholds,
        dates,
        range,
        n,
        grain,
        compare,
        calc,
        top,
        ascending,
        List.of(),
        extra);
  }

  /** The same frame with other limits. */
  QuestionFrame limited(List<Threshold> thresholds) {
    return new QuestionFrame(
        metrics,
        dimensions,
        filters,
        excluded,
        thresholds,
        dates,
        range,
        n,
        grain,
        compare,
        calc,
        top,
        ascending,
        List.of(),
        extra);
  }

  /** The same frame with another ranking. */
  QuestionFrame ranked(@Nullable Integer top, boolean ascending) {
    return new QuestionFrame(
        metrics,
        dimensions,
        filters,
        excluded,
        thresholds,
        dates,
        range,
        n,
        grain,
        compare,
        calc,
        top,
        ascending,
        understood,
        extra);
  }

  /** The filters as an semq/v1 filter tree, or null. */
  public @Nullable FilterNode filterNode() {
    List<FilterNode> leaves = new ArrayList<>();
    filters.forEach((dim, values) ->
        leaves.add(
            values.size() == 1
                ? FilterNode.leaf(dim, "eq", values.get(0))
                : FilterNode.leaf(dim, "in", values)));
    if (extra.either()) {
      FilterNode any = FilterNode.or(List.copyOf(leaves));
      leaves.clear();
      leaves.add(any);
    }
    excluded.forEach((dim, values) ->
        leaves.add(
            values.size() == 1
                ? FilterNode.leaf(dim, "ne", values.get(0))
                : FilterNode.leaf(dim, "not_in", values)));
    extra.rows().forEach(r -> leaves.add(r.node()));
    return all(leaves);
  }

  private static @Nullable FilterNode all(List<FilterNode> leaves) {
    if (leaves.isEmpty()) {
      return null;
    }
    return leaves.size() == 1 ? leaves.get(0) : FilterNode.and(leaves);
  }

  /** Builds the semq/v1 query. */
  public SemanticQuery toQuery() {
    Extra.Detail detail = extra.detail();
    if (detail != null) {
      return listed(detail);
    }
    TimeSpec time =
        range == null && dates == null && grain == null && compare == null
            ? null
            : new TimeSpec(
                null,
                grain,
                dates != null
                    ? TimeSpec.TimeRange.absolute(dates.start(), dates.end())
                    : range == null ? null : TimeSpec.TimeRange.relative(range, n),
                compare == null ? List.of() : List.of(compare),
                null,
                null);
    List<OrderBy> order = new ArrayList<>();
    if (extra.ranked() != null) {
      order.add(new OrderBy(changeColumn(), !ascending));
    } else if (extra.ratio() && grain == null && !dimensions.isEmpty()) {
      order.add(new OrderBy(Extra.RATIO, !ascending));
    } else if (top != null) {
      order.add(new OrderBy(metrics.get(0), !ascending));
    } else if (grain == null) {
      ordered().ifPresent(order::add);
    }
    return new SemanticQuery(
        SemanticQuery.VERSION,
        null,
        metrics.stream().map(MetricRef::of).toList(),
        derived(),
        dimensions.stream().map(DimensionRef::of).toList(),
        filterNode(),
        all(having()),
        time,
        order,
        top,
        null);
  }

  /** 逐条列出原始记录，最近发生的在前。 */
  private SemanticQuery listed(Extra.Detail detail) {
    return new SemanticQuery(
        SemanticQuery.VERSION,
        null,
        List.of(MetricRef.of(detail.measure())),
        List.of(),
        detail.columns().stream().map(DimensionRef::of).toList(),
        filterNode(),
        null,
        new TimeSpec(
            null,
            "day",
            dates != null
                ? TimeSpec.TimeRange.absolute(dates.start(), dates.end())
                : range == null ? null : TimeSpec.TimeRange.relative(range, n),
            List.of(),
            null,
            null),
        List.of(
            top == null ? new OrderBy("period", true) : new OrderBy(detail.measure(), !ascending)),
        top,
        new SemanticQuery.Options("detail", null, "prefer", null));
  }

  private List<FilterNode> having() {
    List<FilterNode> out = new ArrayList<>();
    thresholds.forEach(t -> out.add(t.node(compare)));
    Extra.Streak streak = extra.streak();
    if (streak != null) {
      out.add(FilterNode.leaf(streak.column(metrics.getFirst()), "eq", 1));
    }
    if (extra.ranked() != null) {
      // 「下降最多」只列出确实下降的分组。
      out.add(FilterNode.leaf(changeColumn(), ascending ? "lt" : "gt", 0));
    }
    return out;
  }

  private String changeColumn() {
    String metric = metrics.getFirst();
    return Extra.BY_AMOUNT.equals(extra.ranked())
        ? metric + "_delta"
        : Extra.BY_RATE.equals(extra.ranked())
            ? metric + "_" + compare
            : metric + "_" + compare + "_diff";
  }

  /** The calculated columns: 占比 or 日均 of every metric, and what the limits are on. */
  public List<Derived> derived() {
    Set<Derived> out = new LinkedHashSet<>();
    if (calc != null) {
      metrics.forEach(m -> out.add(Threshold.derived(m, calc)));
    }
    thresholds.stream().map(Threshold::derived).filter(Objects::nonNull).forEach(out::add);
    if (extra.ratio()) {
      out.add(
          new Derived(Extra.RATIO, "ratio(" + metrics.getFirst() + ", " + metrics.getLast() + ")"));
    }
    Extra.Streak streak = extra.streak();
    if (streak != null) {
      String metric = metrics.getFirst();
      out.add(new Derived(streak.column(metric), streak.expr(metric)));
    }
    if (Extra.BY_AMOUNT.equals(extra.ranked())) {
      out.add(new Derived(changeColumn(), "delta(" + metrics.getFirst() + ")"));
    }
    return List.copyOf(out);
  }

  /** 占比从大到小看，按变化筛选时变化最大的在前。 */
  private Optional<OrderBy> ordered() {
    if (dimensions.isEmpty()) {
      return Optional.empty();
    }
    for (Threshold t : thresholds) {
      if (t.ofChange()) {
        return Optional.of(new OrderBy(t.column(compare), t.op().startsWith("g")));
      }
    }
    boolean sized = SHARE.equals(calc) || thresholds.stream().anyMatch(t -> t.derived() != null);
    return sized ? Optional.of(new OrderBy(metrics.getFirst(), true)) : Optional.empty();
  }

  /** The same frame with another description. */
  public QuestionFrame withUnderstood(List<String> text) {
    return new QuestionFrame(
        metrics,
        dimensions,
        filters,
        excluded,
        thresholds,
        dates,
        range,
        n,
        grain,
        compare,
        calc,
        top,
        ascending,
        text,
        extra);
  }

  /** The same frame with other requirements beyond the plain conditions. */
  QuestionFrame extended(Extra extra) {
    return new QuestionFrame(
        metrics,
        dimensions,
        filters,
        excluded,
        thresholds,
        dates,
        range,
        n,
        grain,
        compare,
        calc,
        top,
        ascending,
        understood,
        extra);
  }

  /** The frame as plain values, stored on answer events as the next turn's context. */
  public Map<String, Object> toMap() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("metrics", metrics);
    m.put("dimensions", dimensions);
    m.put("filters", filters);
    if (!excluded.isEmpty()) {
      m.put("excluded", excluded);
    }
    if (!thresholds.isEmpty()) {
      m.put("thresholds", thresholds.stream().map(Threshold::toMap).toList());
    }
    if (dates != null) {
      m.put("start", dates.start().toString());
      m.put("end", dates.end().toString());
    }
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
    if (calc != null) {
      m.put("calc", calc);
    }
    if (top != null) {
      m.put("top", top);
    }
    m.put("ascending", ascending);
    if (!extra.none()) {
      m.put("extra", extra.toMap());
    }
    return m;
  }

  /** Reads {@link #toMap()} back, as stored or as parsed from JSON; null when it is not a frame. */
  public static @Nullable QuestionFrame fromMap(@Nullable Object raw) {
    if (!(raw instanceof Map<?, ?> m) || !(m.get("metrics") instanceof List<?> ms)) {
      return null;
    }
    return new QuestionFrame(
        strings(ms),
        strings(m.get("dimensions")),
        values(m.get("filters")),
        values(m.get("excluded")),
        Threshold.fromMaps(m.get("thresholds")),
        m.get("start") instanceof String s && m.get("end") instanceof String e
            ? new Dates(LocalDate.parse(s), LocalDate.parse(e))
            : null,
        m.get("range") instanceof String r ? r : null,
        m.get("n") instanceof Number x ? Integer.valueOf(x.intValue()) : null,
        m.get("grain") instanceof String g ? g : null,
        m.get("compare") instanceof String c ? c : null,
        m.get("calc") instanceof String k ? k : null,
        m.get("top") instanceof Number t ? Integer.valueOf(t.intValue()) : null,
        Boolean.TRUE.equals(m.get("ascending")),
        List.of(),
        Extra.fromMap(m.get("extra")));
  }

  private static Map<String, List<String>> values(@Nullable Object raw) {
    Map<String, List<String>> out = new LinkedHashMap<>();
    if (raw instanceof Map<?, ?> m) {
      m.forEach((k, v) -> out.put(String.valueOf(k), strings(v)));
    }
    return out;
  }

  private static List<String> strings(@Nullable Object v) {
    List<String> out = new ArrayList<>();
    if (v instanceof List<?> l) {
      l.forEach(x -> out.add(String.valueOf(x)));
    }
    return out;
  }

  /** Whether this frame says everything a query does; a query may hold more than a frame can. */
  public boolean expresses(SemanticQuery q) {
    SemanticQuery same = toQuery();
    return same.derived().equals(q.derived())
        && Objects.equals(same.having(), q.having())
        && Objects.equals(same.filters(), q.filters())
        && Objects.equals(same.time(), q.time());
  }

  /** Whether the limits of this frame are all of a query's. */
  public boolean limits(SemanticQuery q) {
    return Objects.equals(toQuery().having(), q.having());
  }

  private static Map<String, List<String>> values(@Nullable FilterNode node, String... ops) {
    Map<String, List<String>> out = new LinkedHashMap<>();
    if (node != null && node.or() == null) {
      for (FilterNode leaf : node.leaves()) {
        if (leaf.field() != null && List.of(ops).contains(String.valueOf(leaf.op()))) {
          Object v = leaf.value();
          out.put(leaf.field(), strings(v instanceof List<?> ? v : List.of(String.valueOf(v))));
        }
      }
    }
    return out;
  }

  private static List<Threshold> thresholds(SemanticQuery q) {
    List<Threshold> out = new ArrayList<>();
    FilterNode having = q.having();
    if (having != null && having.or() == null) {
      for (FilterNode leaf : having.leaves()) {
        Threshold limit = Threshold.of(leaf, q);
        if (limit != null) {
          out.add(limit);
        }
      }
    }
    return out;
  }

  /** The calculation a query does for all of its metrics, or null. */
  private static @Nullable String calc(SemanticQuery q) {
    for (String kind : List.of(SHARE, DAILY)) {
      if (q.metrics().stream()
          .allMatch(m -> q.derived().contains(Threshold.derived(m.metric(), kind)))) {
        return kind;
      }
    }
    return null;
  }

  /** What a written query asks for: values, limits, time and ordering by a metric. */
  public static QuestionFrame fromQuery(SemanticQuery q, List<String> understood) {
    TimeSpec t = q.time();
    TimeSpec.TimeRange r = t == null ? null : t.range();
    List<OrderBy> order = q.orderBy();
    boolean byMetric =
        !order.isEmpty()
            && q.metrics().stream().anyMatch(x -> x.metric().equals(order.get(0).field()));
    return new QuestionFrame(
        q.metrics().stream().map(MetricRef::metric).toList(),
        q.dimensions().stream().map(DimensionRef::dimension).toList(),
        values(q.filters(), "eq", "in"),
        values(q.filters(), "ne", "not_in"),
        thresholds(q),
        r == null || r.start() == null || r.end() == null ? null : new Dates(r.start(), r.end()),
        r == null ? null : r.relative(),
        r == null ? null : r.n(),
        t == null ? null : t.grain(),
        t == null || t.compare().isEmpty() ? null : t.compare().get(0),
        calc(q),
        byMetric ? q.limit() : null,
        byMetric && !order.get(0).desc(),
        understood,
        Extra.NONE);
  }
}
