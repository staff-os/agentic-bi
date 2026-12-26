package io.staffos.analysis;

import io.staffos.analysis.AnalysisLayout.LayoutCondition;
import io.staffos.analysis.AnalysisLayout.LayoutFilter;
import io.staffos.analysis.AnalysisLayout.LayoutSort;
import io.staffos.analysis.AnalysisLayout.LayoutTime;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.SemanticQuery.OrderBy;
import io.staffos.query.protocol.TimeSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Translates between an analysis layout and a semantic query. This is the only place the rules
 * live: running, saving, adding to a dashboard and opening an answer in the workbench all go
 * through it.
 */
public final class LayoutQueries {

    private LayoutQueries() {}

    /**
     * A query turned into a layout.
     *
     * @param layout what the workbench shows
     * @param dropped parts of the query the workbench cannot show, in plain words
     */
    public record FromQuery(AnalysisLayout layout, List<String> dropped) {
        public FromQuery {
            dropped = List.copyOf(dropped);
        }
    }

    /** The semantic query a layout stands for. */
    public static SemanticQuery toQuery(AnalysisLayout l) {
        List<MetricRef> metrics = l.metrics().stream().map(MetricRef::of).toList();
        List<DimensionRef> dims = l.dimensions().stream().map(DimensionRef::of).toList();
        List<FilterNode> where = new ArrayList<>();
        for (LayoutFilter f : l.filters()) {
            Object value =
                    "like".equals(f.op()) ? like(f.values().get(0)) : List.copyOf(f.values());
            where.add(FilterNode.leaf(f.dimension(), f.op(), value));
        }
        List<FilterNode> having = new ArrayList<>();
        for (LayoutCondition c : l.conditions()) {
            Object value = "between".equals(c.op()) ? List.copyOf(c.values()) : c.values().get(0);
            having.add(FilterNode.leaf(c.metric(), c.op(), value));
        }
        LayoutTime t = l.time();
        TimeSpec time =
                new TimeSpec(
                        null,
                        t.grain(),
                        t.range(),
                        t.compare() == null ? List.of() : List.of(t.compare()),
                        null,
                        null);
        List<OrderBy> order = new ArrayList<>();
        LayoutSort sort = l.sort();
        if (sort != null) {
            order.add(new OrderBy(sort.by(), sort.desc()));
        } else if (t.grain() != null) {
            order.add(new OrderBy(AnalysisLayout.PERIOD, false));
        } else if (!l.dimensions().isEmpty()) {
            order.add(new OrderBy(l.metrics().get(0), true));
        }
        return new SemanticQuery(
                SemanticQuery.VERSION,
                // The dataset only narrows the field panel; the engine picks where each metric
                // lives.
                null,
                metrics,
                List.of(),
                dims,
                combine(where),
                combine(having),
                time,
                order,
                l.limit(),
                new SemanticQuery.Options(l.total() ? "total" : "none", null, "prefer", null));
    }

    /** The layout closest to a query, with what had to be left out. */
    public static FromQuery fromQuery(SemanticQuery q) {
        TimeSpec queryTime = q.time();
        if (q.needsFullCalculation()
                || q.metrics().stream().anyMatch(m -> m.projection() != null)
                || queryTime != null && queryTime.allRecords()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "分析台无法保留临时计算或全部记录范围，请选择已发布的指标和时间范围");
        }
        List<String> dropped = new ArrayList<>();
        List<String> metrics = q.metrics().stream().map(MetricRef::metric).distinct().toList();
        if (metrics.size() > AnalysisLayout.MAX_METRICS) {
            dropped.add("超过 " + AnalysisLayout.MAX_METRICS + " 个的指标");
            metrics = metrics.subList(0, AnalysisLayout.MAX_METRICS);
        }
        List<String> dims =
                q.dimensions().stream().map(DimensionRef::dimension).distinct().toList();
        List<String> rows = dims;
        String column = null;
        if (dims.size() > AnalysisLayout.MAX_ROWS) {
            rows = dims.subList(0, AnalysisLayout.MAX_ROWS);
            column = dims.get(AnalysisLayout.MAX_ROWS);
            if (dims.size() > AnalysisLayout.MAX_ROWS + 1) {
                dropped.add("超过 " + (AnalysisLayout.MAX_ROWS + 1) + " 个的维度");
            }
        }
        if (!q.derived().isEmpty()) {
            dropped.add(
                    "派生计算（"
                            + String.join(
                                    "、",
                                    q.derived().stream()
                                            .map(LayoutQueries::says)
                                            .distinct()
                                            .toList())
                            + "）");
        }
        List<LayoutFilter> filters = new ArrayList<>();
        for (FilterNode leaf : leaves(q.filters(), dropped, "筛选")) {
            LayoutFilter f = filter(leaf);
            if (f == null) {
                dropped.add("筛选「" + leaf.field() + " " + leaf.op() + "」");
            } else {
                filters.add(f);
            }
        }
        List<LayoutCondition> conditions = new ArrayList<>();
        for (FilterNode leaf : leaves(q.having(), dropped, "指标条件")) {
            LayoutCondition c = condition(leaf);
            if (c == null || !metrics.contains(c.metric())) {
                dropped.add(condition(leaf, q));
            } else {
                conditions.add(c);
            }
        }
        LayoutTime time = time(q.time(), dropped);
        // 计算列没有带入，不能再按它排序。
        boolean byDerived =
                !q.orderBy().isEmpty()
                        && q.derived().stream()
                                .anyMatch(d -> d.name().equals(q.orderBy().get(0).field()));
        LayoutSort sort =
                q.orderBy().isEmpty() || byDerived
                        ? null
                        : new LayoutSort(q.orderBy().get(0).field(), q.orderBy().get(0).desc());
        if (q.detailRows()) {
            dropped.add("逐条记录的明细（分析台显示汇总）");
        }
        boolean total = "total".equals(q.effectiveOptions().rollup());
        AnalysisLayout layout =
                new AnalysisLayout(
                        q.dataset(),
                        metrics,
                        rows,
                        column,
                        time,
                        filters,
                        conditions,
                        sort,
                        limitFor(q.limit()),
                        total,
                        "auto",
                        java.util.List.of());
        return new FromQuery(layout, dropped);
    }

    private static LayoutTime time(@Nullable TimeSpec spec, List<String> dropped) {
        if (spec == null) {
            return LayoutTime.NONE;
        }
        String compare = spec.compare().isEmpty() ? null : spec.compare().get(0);
        if (compare != null && !AnalysisLayout.COMPARES.contains(compare)) {
            dropped.add("对比方式 " + compare);
            compare = null;
        }
        String grain = compare != null ? null : spec.grain();
        String days = spec.days();
        if (days != null) {
            dropped.add("只看" + says(days));
        }
        TimeSpec.TimeRange range = spec.range();
        if (range != null && range.lastYear() != null) {
            if ("yoy".equals(compare)) {
                dropped.add("与去年同一节日的对比");
                compare = null;
            }
            range = new TimeSpec.TimeRange(range.relative(), range.n(), range.start(), range.end());
        }
        return new LayoutTime(grain, range, compare);
    }

    /** What a kind of day is called in titles and notes. */
    public static String says(String days) {
        return switch (days) {
            case TimeSpec.WORKDAY -> "工作日";
            case TimeSpec.OFFDAY -> "休息日";
            default -> "法定节假日";
        };
    }

    private static String says(SemanticQuery.Derived d) {
        String expr = d.expr();
        return switch (expr.replaceFirst("(?s)\\(.*", "")) {
            case "share" -> "占比";
            case "daily" -> "日均值";
            case "vs_average" -> "与平均值比较";
            case "rank_top" -> "排名百分比";
            case "rank_bottom" -> "倒数排名百分比";
            case "ratio" -> "两个指标的比例";
            case "falls", "rises" -> "连续变化";
            case "delta" -> "变化量";
            default -> d.name();
        };
    }

    private static String condition(FilterNode leaf, SemanticQuery q) {
        String field = String.valueOf(leaf.field());
        for (SemanticQuery.Derived d : q.derived()) {
            if (d.name().equals(field)) {
                return says(d) + "条件";
            }
        }
        TimeSpec time = q.time();
        for (String c : time == null ? List.<String>of() : time.compare()) {
            if (field.endsWith("_" + c) || field.endsWith("_" + c + "_diff")) {
                return (c.equals("yoy") ? "同比" : "环比") + "条件";
            }
        }
        return "指标条件「" + field + " " + leaf.op() + "」";
    }

    /** The smallest offered row limit that holds the asked one. */
    static int limitFor(@Nullable Integer asked) {
        if (asked == null) {
            return AnalysisLayout.DEFAULT_LIMIT;
        }
        for (int l : AnalysisLayout.LIMITS) {
            if (l >= asked) {
                return l;
            }
        }
        return AnalysisLayout.LIMITS.get(AnalysisLayout.LIMITS.size() - 1);
    }

    private static @Nullable FilterNode combine(List<FilterNode> nodes) {
        if (nodes.isEmpty()) {
            return null;
        }
        return nodes.size() == 1 ? nodes.get(0) : FilterNode.and(nodes);
    }

    private static String like(String value) {
        return value.contains("%") ? value : "%" + value + "%";
    }

    /** The leaves of an AND tree; an OR anywhere is left out and reported. */
    private static List<FilterNode> leaves(
            @Nullable FilterNode node, List<String> dropped, String what) {
        if (node == null) {
            return List.of();
        }
        if (node.isLeaf()) {
            return List.of(node);
        }
        List<FilterNode> or = node.or();
        if (or != null) {
            dropped.add("「或」组合的" + what);
            return List.of();
        }
        List<FilterNode> out = new ArrayList<>();
        List<FilterNode> and = node.and();
        for (FilterNode child : and == null ? List.<FilterNode>of() : and) {
            out.addAll(leaves(child, dropped, what));
        }
        return out;
    }

    private static @Nullable LayoutFilter filter(FilterNode leaf) {
        String field = leaf.field();
        String op = leaf.op();
        if (field == null || op == null) {
            return null;
        }
        List<String> values = strings(leaf.value());
        return switch (op) {
            case "in", "not_in" -> values.isEmpty() ? null : new LayoutFilter(field, op, values);
            case "eq" ->
                    values.isEmpty() ? null : new LayoutFilter(field, "in", values.subList(0, 1));
            case "ne" ->
                    values.isEmpty()
                            ? null
                            : new LayoutFilter(field, "not_in", values.subList(0, 1));
            case "like" ->
                    values.isEmpty()
                            ? null
                            : new LayoutFilter(field, "like", List.of(unlike(values.get(0))));
            default -> null;
        };
    }

    private static @Nullable LayoutCondition condition(FilterNode leaf) {
        String field = leaf.field();
        String op = leaf.op();
        if (field == null || op == null || !AnalysisLayout.CONDITION_OPS.contains(op)) {
            return null;
        }
        List<Double> values = new ArrayList<>();
        for (String v : strings(leaf.value())) {
            try {
                values.add(Double.valueOf(v));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        int need = "between".equals(op) ? 2 : 1;
        return values.size() == need ? new LayoutCondition(field, op, values) : null;
    }

    private static String unlike(String v) {
        String s = v.startsWith("%") ? v.substring(1) : v;
        return s.endsWith("%") ? s.substring(0, s.length() - 1) : s;
    }

    private static List<String> strings(@Nullable Object value) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        if (value instanceof Map<?, ?>) {
            return List.of();
        }
        return List.of(String.valueOf(value));
    }
}
