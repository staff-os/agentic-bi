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
 * @param calc {@link #SHARE} or {@link #DAILY}, calculated from every metric, or {@link #RATIO},
 *     the first of two metrics divided by the second; null for plain figures
 * @param top row limit for rankings
 * @param ascending ranking direction
 * @param by what a ranking goes by when it is not the metric itself: {@link Threshold#CHANGE},
 *     {@link Threshold#POINTS} or {@link #AMOUNT}, the change since the compared period
 * @param understood what was recognized, shown to the user
 * @param extra requirements beyond the plain conditions: 或者, limits on single records, 连续变化 and
 *     details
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
        @Nullable String by,
        List<String> understood,
        Extra extra) {

    /** Each group's part of the total. */
    static final String SHARE = "share";

    /** The average per calendar day. */
    static final String DAILY = "daily";

    /** The change in the metric's own unit; only a ranking can go by it. */
    static final String AMOUNT = "amount";

    /** The first metric divided by the second. */
    static final String RATIO = "ratio";

    /** The result column of a {@link #RATIO}; limits on it use this name in place of a metric. */
    static final String RATIO_COLUMN = "metric_ratio";

    public QuestionFrame {
        metrics = io.staffos.common.Copies.list(metrics);
        dimensions = io.staffos.common.Copies.list(dimensions);
        filters = io.staffos.common.Copies.map(filters);
        excluded = io.staffos.common.Copies.map(excluded);
        String kept = RATIO.equals(calc) && metrics.size() != 2 ? null : calc;
        calc = kept;
        if (by != null
                && (compare == null || Threshold.SHARE_POINTS.equals(by) && !SHARE.equals(kept))) {
            // 不再对比后，按变化的排名也不成立，不能悄悄改成按指标值排名。
            top = null;
            ascending = false;
        }
        by = top == null ? null : by;
        // 去掉对比或占比后，针对它们的数值条件也不再成立。
        thresholds =
                thresholds.stream()
                        .filter(t -> compare != null || !t.ofChange())
                        .filter(t -> t.fits(kept))
                        .toList();
        understood = io.staffos.common.Copies.list(understood);
        // 去掉它们依赖的条件后，这些要求也不再成立。
        extra =
                new Extra(
                        extra.either() && filters.size() == 2,
                        extra.rows(),
                        metrics.size() == 1 && !dimensions.isEmpty() ? extra.streak() : null,
                        extra.detail(),
                        extra.days(),
                        keepsOrder(grain, dimensions, metrics, kept, thresholds)
                                        && top == null
                                        && extra.detail() == null
                                ? extra.sorted()
                                : null,
                        dates == null ? null : extra.cutoffPeriod());
    }

    /** 时间序列或单指标分组允许显式排序。占比和百分位的固有排序由计算口径自己生成。 */
    private static boolean keepsOrder(
            @Nullable String grain,
            List<String> dimensions,
            List<String> metrics,
            @Nullable String calc,
            List<Threshold> thresholds) {
        if (grain != null) {
            return dimensions.isEmpty();
        }
        return !dimensions.isEmpty()
                && metrics.size() == 1
                && calc == null
                && thresholds.stream().noneMatch(t -> t.derived() != null);
    }

    /** 改写追问帧的唯一入口：只写要改的部分，其余自动保留，新增字段也不会漏。 */
    Editor edit() {
        return new Editor(this);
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
        return edit().metrics(metrics)
                .dimensions(dimensions)
                .filters(filters)
                .excluded(excluded)
                .thresholds(
                        dimensions.isEmpty() && grain == null
                                ? List.of()
                                : thresholds.stream().filter(t -> t.on(metrics)).toList())
                .understood(List.of())
                .build();
    }

    /** The same frame with another comparison, or none. */
    QuestionFrame compared(@Nullable String compare) {
        return edit().compare(compare).understood(List.of()).build();
    }

    /** The same frame with another calculation, or none. */
    QuestionFrame calculated(@Nullable String calc) {
        return edit().calc(calc).understood(List.of()).build();
    }

    /** The same frame with another time grain, or none. */
    QuestionFrame grained(@Nullable String grain) {
        return edit().grain(grain).understood(List.of()).build();
    }

    /** The same frame with other limits. */
    QuestionFrame limited(List<Threshold> thresholds) {
        return edit().thresholds(thresholds).understood(List.of()).build();
    }

    /** The same frame with another ranking. */
    QuestionFrame ranked(@Nullable Integer top, boolean ascending) {
        return edit().top(top).ascending(ascending).build();
    }

    /** 无行数上限的排序也必须与筛选一起保存，供下一轮和历史回放还原。 */
    public QuestionFrame sortedByValue(boolean lowestFirst) {
        return extended(extra.withSorted(lowestFirst ? Extra.LOWEST : Extra.HIGHEST));
    }

    /** Whether the period is 近 N 天、周、月 with several of them. */
    public boolean rolling() {
        return TimePhrases.rolling(range, n);
    }

    /** The period the question asked for, or null when it named none. */
    public TimeSpec.@Nullable TimeRange asked() {
        TimeSpec time = toQuery().time();
        return time == null ? null : time.range();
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
                range == null
                                && dates == null
                                && grain == null
                                && compare == null
                                && extra.days() == null
                        ? null
                        : new TimeSpec(
                                null,
                                grain,
                                dates != null
                                        ? dates.range()
                                        : range == null
                                                ? null
                                                : TimeSpec.TimeRange.relative(range, n),
                                compare == null ? List.of() : List.of(compare),
                                null,
                                null,
                                extra.days());
        List<OrderBy> order = new ArrayList<>();
        if (top != null) {
            order.add(new OrderBy(ranking(), !ascending));
        } else if (extra.sorted() != null) {
            order.add(new OrderBy(ranking(), !Extra.LOWEST.equals(extra.sorted())));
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
                                ? dates.range()
                                : range == null ? null : TimeSpec.TimeRange.relative(range, n),
                        List.of(),
                        null,
                        null,
                        extra.days()),
                List.of(
                        top == null
                                ? new OrderBy("period", true)
                                : new OrderBy(detail.measure(), !ascending)),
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
        return out;
    }

    /** What a change is about: the ratio when there is one, else the first metric. */
    String changing() {
        return RATIO.equals(calc) ? RATIO_COLUMN : metrics.getFirst();
    }

    /** The column a ranking goes by. */
    private String ranking() {
        if (AMOUNT.equals(by)) {
            return amount(metrics.getFirst()).name();
        }
        if (by != null) {
            return new Threshold(changing(), "lt", java.math.BigDecimal.ZERO, by).column(compare);
        }
        return changing();
    }

    private static Derived amount(String metric) {
        return new Derived(metric + "_delta", "delta(" + metric + ")");
    }

    /** The column of the first metric divided by the second. */
    private static Derived ratio(List<String> metrics) {
        return new Derived(
                RATIO_COLUMN, "ratio(" + metrics.getFirst() + ", " + metrics.getLast() + ")");
    }

    /** The calculated columns: 占比 or 日均 of every metric, or their ratio, and what limits are on. */
    public List<Derived> derived() {
        Set<Derived> out = new LinkedHashSet<>();
        if (RATIO.equals(calc)) {
            out.add(ratio(metrics));
        } else if (calc != null) {
            metrics.forEach(m -> out.add(Threshold.derived(m, calc)));
        }
        if (AMOUNT.equals(by)) {
            out.add(amount(metrics.getFirst()));
        }
        thresholds.stream().map(Threshold::derived).filter(Objects::nonNull).forEach(out::add);
        Extra.Streak streak = extra.streak();
        if (streak != null) {
            String metric = metrics.getFirst();
            out.add(new Derived(streak.column(metric), streak.expr(metric)));
        }
        return List.copyOf(out);
    }

    /** 占比和比例从大到小看，按变化筛选时变化最大的在前。 */
    private Optional<OrderBy> ordered() {
        if (dimensions.isEmpty()) {
            return Optional.empty();
        }
        for (Threshold t : thresholds) {
            if (t.ofChange()) {
                return Optional.of(new OrderBy(t.column(compare), t.op().startsWith("g")));
            }
        }
        boolean sized =
                SHARE.equals(calc)
                        || RATIO.equals(calc)
                        || thresholds.stream().anyMatch(t -> t.derived() != null);
        boolean lowest = thresholds.stream().anyMatch(t -> Threshold.RANK_BOTTOM.equals(t.kind()));
        return sized ? Optional.of(new OrderBy(ranking(), !lowest)) : Optional.empty();
    }

    /** 把执行时确定的时间带入后续问题，不从查询反推或重建筛选、排序。 */
    public QuestionFrame withPeriod(TimeSpec.TimeRange period) {
        return edit().dates(Dates.of(period))
                .range(period.relative())
                .n(period.n())
                .extra(
                        extra.cutoffPeriod() == null || period.equals(asked())
                                ? extra
                                : extra.withCutoff(null))
                .build();
    }

    /** The same frame with another description. */
    public QuestionFrame withUnderstood(List<String> text) {
        return edit().understood(text).build();
    }

    /** The same frame with other requirements beyond the plain conditions. */
    QuestionFrame extended(Extra extra) {
        return edit().extra(extra).build();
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
            Dates.Holiday holiday = dates.holiday();
            if (holiday != null) {
                Map<String, Object> h = new LinkedHashMap<>();
                h.put("name", holiday.name());
                h.put("year", holiday.year());
                Dates before = holiday.lastYear();
                if (before != null) {
                    h.put("start", before.start().toString());
                    h.put("end", before.end().toString());
                }
                m.put("holiday", h);
            }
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
        if (by != null) {
            m.put("by", by);
        }
        if (!extra.none() || extra.cutoffPeriod() != null) {
            m.put("extra", extra.toMap());
        }
        return m;
    }

    /** Reads {@link #toMap()} back, as stored or as parsed from JSON; null when it is not a frame. */
    public static @Nullable QuestionFrame fromMap(@Nullable Object raw) {
        if (!(raw instanceof Map<?, ?> m) || !(m.get("metrics") instanceof List<?> ms)) {
            return null;
        }
        // 合并前的会话把比例和变化排名存在 extra 里。
        Map<?, ?> old = m.get("extra") instanceof Map<?, ?> x ? x : Map.of();
        String by = m.get("by") instanceof String b ? b : Extra.oldRanking(old.get("ranked"));
        boolean ascending = Boolean.TRUE.equals(m.get("ascending"));
        List<Threshold> thresholds = new ArrayList<>(Threshold.fromMaps(m.get("thresholds")));
        if (old.get("ranked") != null) {
            thresholds.add(
                    Change.moved(
                            String.valueOf(ms.getFirst()),
                            Threshold.POINTS.equals(by) ? Threshold.POINTS : Threshold.CHANGE,
                            ascending));
        }
        return new QuestionFrame(
                strings(ms),
                strings(m.get("dimensions")),
                values(m.get("filters")),
                values(m.get("excluded")),
                thresholds,
                m.get("start") instanceof String s && m.get("end") instanceof String e
                        ? new Dates(
                                LocalDate.parse(s), LocalDate.parse(e), holiday(m.get("holiday")))
                        : null,
                m.get("range") instanceof String r ? r : null,
                m.get("n") instanceof Number c ? Integer.valueOf(c.intValue()) : null,
                m.get("grain") instanceof String g ? g : null,
                m.get("compare") instanceof String c ? c : null,
                m.get("calc") instanceof String k
                        ? k
                        : Boolean.TRUE.equals(old.get("ratio")) ? RATIO : null,
                m.get("top") instanceof Number t ? Integer.valueOf(t.intValue()) : null,
                ascending,
                by,
                List.of(),
                Extra.fromMap(m.get("extra")));
    }

    private static Dates.@Nullable Holiday holiday(@Nullable Object raw) {
        return raw instanceof Map<?, ?> h && h.get("year") instanceof Number year
                ? new Dates.Holiday(
                        String.valueOf(h.get("name")),
                        year.intValue(),
                        h.get("start") instanceof String s && h.get("end") instanceof String e
                                ? new Dates(LocalDate.parse(s), LocalDate.parse(e))
                                : null)
                : null;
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
                    out.put(
                            leaf.field(),
                            strings(v instanceof List<?> ? v : List.of(String.valueOf(v))));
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
        if (q.metrics().size() == 2
                && q.derived()
                        .contains(ratio(q.metrics().stream().map(MetricRef::metric).toList()))) {
            return RATIO;
        }
        for (String kind : List.of(SHARE, DAILY)) {
            if (q.metrics().stream()
                    .allMatch(m -> q.derived().contains(Threshold.derived(m.metric(), kind)))) {
                return kind;
            }
        }
        return null;
    }

    /** What a query ranks by when it is the change of its first metric, or null. */
    private static @Nullable String by(SemanticQuery q) {
        TimeSpec time = q.time();
        if (time == null
                || time.compare().isEmpty()
                || q.orderBy().isEmpty()
                || q.limit() == null) {
            return null;
        }
        String field = q.orderBy().getFirst().field();
        String metric = q.metrics().getFirst().metric();
        if (field.equals(amount(metric).name()) && q.derived().contains(amount(metric))) {
            return AMOUNT;
        }
        String changing = RATIO.equals(calc(q)) ? RATIO_COLUMN : metric;
        for (String kind : List.of(Threshold.CHANGE, Threshold.POINTS, Threshold.SHARE_POINTS)) {
            Threshold t = new Threshold(changing, "lt", java.math.BigDecimal.ZERO, kind);
            if (field.equals(t.column(time.compare().getFirst()))) {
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
        String by = by(q);
        boolean ranked =
                !order.isEmpty()
                        && (by != null
                                || (RATIO.equals(calc(q))
                                        ? order.get(0).field().equals(RATIO_COLUMN)
                                        : q.metrics().stream()
                                                .anyMatch(x ->
                                                        x.metric().equals(order.get(0).field()))));
        return new QuestionFrame(
                q.metrics().stream().map(MetricRef::metric).toList(),
                q.dimensions().stream().map(DimensionRef::dimension).toList(),
                values(q.filters(), "eq", "in"),
                values(q.filters(), "ne", "not_in"),
                thresholds(q),
                Dates.of(r),
                r == null ? null : r.relative(),
                r == null ? null : r.n(),
                t == null ? null : t.grain(),
                t == null || t.compare().isEmpty() ? null : t.compare().get(0),
                calc(q),
                ranked ? q.limit() : null,
                ranked && q.limit() != null && !order.get(0).desc(),
                by,
                understood,
                Extra.NONE
                        .withDays(t == null ? null : t.days())
                        .withSorted(
                                !ranked || q.limit() != null
                                        ? null
                                        : order.get(0).desc() ? Extra.HIGHEST : Extra.LOWEST));
    }

    /** 从已有对象出发的修改，没有提到的部分保持不变。 */
    static final class Editor {
        private List<String> metrics;
        private List<String> dimensions;
        private Map<String, List<String>> filters;
        private Map<String, List<String>> excluded;
        private List<Threshold> thresholds;
        private @Nullable Dates dates;
        private @Nullable String range;
        private @Nullable Integer n;
        private @Nullable String grain;
        private @Nullable String compare;
        private @Nullable String calc;
        private @Nullable Integer top;
        private boolean ascending;
        private @Nullable String by;
        private List<String> understood;
        private Extra extra;

        private Editor(QuestionFrame from) {
            metrics = from.metrics;
            dimensions = from.dimensions;
            filters = from.filters;
            excluded = from.excluded;
            thresholds = from.thresholds;
            dates = from.dates;
            range = from.range;
            n = from.n;
            grain = from.grain;
            compare = from.compare;
            calc = from.calc;
            top = from.top;
            ascending = from.ascending;
            by = from.by;
            understood = from.understood;
            extra = from.extra;
        }

        Editor metrics(List<String> next) {
            metrics = next;
            return this;
        }

        Editor dimensions(List<String> next) {
            dimensions = next;
            return this;
        }

        Editor filters(Map<String, List<String>> next) {
            filters = next;
            return this;
        }

        Editor excluded(Map<String, List<String>> next) {
            excluded = next;
            return this;
        }

        Editor thresholds(List<Threshold> next) {
            thresholds = next;
            return this;
        }

        Editor dates(@Nullable Dates next) {
            dates = next;
            return this;
        }

        Editor range(@Nullable String next) {
            range = next;
            return this;
        }

        Editor n(@Nullable Integer next) {
            n = next;
            return this;
        }

        Editor grain(@Nullable String next) {
            grain = next;
            return this;
        }

        Editor compare(@Nullable String next) {
            compare = next;
            return this;
        }

        Editor calc(@Nullable String next) {
            calc = next;
            return this;
        }

        Editor top(@Nullable Integer next) {
            top = next;
            return this;
        }

        Editor ascending(boolean next) {
            ascending = next;
            return this;
        }

        Editor by(@Nullable String next) {
            by = next;
            return this;
        }

        Editor understood(List<String> next) {
            understood = next;
            return this;
        }

        Editor extra(Extra next) {
            extra = next;
            return this;
        }

        QuestionFrame build() {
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
                    by,
                    understood,
                    extra);
        }
    }
}
