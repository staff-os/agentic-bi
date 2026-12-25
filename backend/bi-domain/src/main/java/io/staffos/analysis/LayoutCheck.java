package io.staffos.analysis;

import io.staffos.analysis.AnalysisLayout.LayoutCondition;
import io.staffos.analysis.AnalysisLayout.LayoutFilter;
import io.staffos.analysis.AnalysisLayout.LayoutSort;
import io.staffos.analysis.AnalysisLayout.LayoutTime;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Checks a layout before it runs or is saved, and trims saved layouts that no longer fit. */
public final class LayoutCheck {

    /** Longest absolute date range, in days. */
    static final long MAX_DAYS = 3 * 366;

    private LayoutCheck() {}

    /** Throws a plain-language error for the first problem in the layout. */
    public static void validate(AnalysisLayout l, SemanticModel m, Scope scope) {
        fields(l, m, scope);
        AnalysisCalculations.validate(l);
        time(l.time());
        filters(l, m);
        conditions(l);
        sort(l);
        if (!AnalysisLayout.LIMITS.contains(l.limit())) {
            fail("前 N 条只能选 " + AnalysisLayout.LIMITS);
        }
        if (!AnalysisLayout.CHARTS.contains(l.chart())) {
            fail("不支持的图表类型：" + l.chart());
        }
    }

    private static void fields(AnalysisLayout l, SemanticModel m, Scope scope) {
        if (l.metrics().isEmpty()) {
            fail("至少选一个指标");
        }
        if (l.metrics().size() > AnalysisLayout.MAX_METRICS) {
            fail("最多选 " + AnalysisLayout.MAX_METRICS + " 个指标");
        }
        if (new HashSet<>(l.metrics()).size() != l.metrics().size()) {
            fail("指标重复了");
        }
        for (String key : l.metrics()) {
            Metric x = m.metric(key).orElse(null);
            if (x == null
                    || !SemanticSearch.visible(m, x.domain(), scope)
                    || AnalysisFields.live(m, x).isEmpty()) {
                fail("指标「" + key + "」不存在或你没有权限查看");
            }
        }
        if (l.rows().size() > AnalysisLayout.MAX_ROWS) {
            fail("行维度最多 " + AnalysisLayout.MAX_ROWS + " 个");
        }
        List<String> dims = l.dimensions();
        if (new HashSet<>(dims).size() != dims.size()) {
            fail("同一个维度不能放两次");
        }
        String dataset = l.dataset();
        if (dataset != null
                && m.dataset(dataset)
                        .filter(d -> SemanticSearch.visible(m, d.domain(), scope))
                        .isEmpty()) {
            fail("数据集「" + dataset + "」不存在或你没有权限查看");
        }
        Set<String> used = new HashSet<>(dims);
        l.filters().forEach(f -> used.add(f.dimension()));
        for (String d : used) {
            Dimension x = m.dimension(d).orElse(null);
            if (x == null || !SemanticSearch.visible(m, x.domain(), scope)) {
                fail("维度「" + d + "」不存在或你没有权限查看");
            }
            AnalysisFields.incompatible(m, l.metrics(), d).ifPresent(LayoutCheck::fail);
        }
    }

    private static void time(LayoutTime t) {
        String grain = t.grain();
        String compare = t.compare();
        if (grain != null && !AnalysisLayout.GRAINS.contains(grain)) {
            fail("不支持的时间粒度：" + grain);
        }
        if (compare != null && !AnalysisLayout.COMPARES.contains(compare)) {
            fail("不支持的对比方式：" + compare);
        }
        if (grain != null && compare != null) {
            fail("按时间拆分时不能同时做同比或环比，请二选一");
        }
        TimeRange r = t.range();
        if (r == null) {
            return;
        }
        LocalDate start = r.start();
        LocalDate end = r.end();
        if (r.relative() == null) {
            if (start == null || end == null) {
                fail("请填写开始和结束日期");
            } else if (end.isBefore(start)) {
                fail("结束日期不能早于开始日期");
            } else if (ChronoUnit.DAYS.between(start, end) > MAX_DAYS) {
                fail("日期范围最长 3 年");
            }
        }
    }

    private static void filters(AnalysisLayout l, SemanticModel m) {
        if (l.filters().size() > AnalysisLayout.MAX_FILTERS) {
            fail("筛选条件最多 " + AnalysisLayout.MAX_FILTERS + " 条");
        }
        for (LayoutFilter f : l.filters()) {
            String name = m.dimension(f.dimension()).map(Dimension::name).orElse(f.dimension());
            if (!AnalysisLayout.FILTER_OPS.contains(f.op())) {
                fail("「" + name + "」的筛选方式不支持：" + f.op());
            }
            if (f.values().isEmpty()
                    || f.values().stream().anyMatch(v -> v == null || v.isBlank())) {
                fail("「" + name + "」的筛选还没有选取值");
            }
            if (f.values().size() > AnalysisLayout.MAX_VALUES) {
                fail("「" + name + "」的筛选取值最多 " + AnalysisLayout.MAX_VALUES + " 个");
            }
            if ("like".equals(f.op()) && f.values().size() != 1) {
                fail("「" + name + "」的「包含」只能填一个词");
            }
        }
    }

    private static void conditions(AnalysisLayout l) {
        if (l.conditions().size() > AnalysisLayout.MAX_CONDITIONS) {
            fail("指标条件最多 " + AnalysisLayout.MAX_CONDITIONS + " 条");
        }
        for (LayoutCondition c : l.conditions()) {
            if (!l.metrics().contains(c.metric())) {
                fail("指标条件只能用已选的指标：" + c.metric());
            }
            if (!AnalysisLayout.CONDITION_OPS.contains(c.op())) {
                fail("不支持的指标条件：" + c.op());
            }
            int need = "between".equals(c.op()) ? 2 : 1;
            if (c.values().size() != need || c.values().stream().anyMatch(v -> v == null)) {
                fail("指标条件「" + c.metric() + "」需要 " + need + " 个数值");
            }
        }
    }

    private static void sort(AnalysisLayout l) {
        LayoutSort s = l.sort();
        if (s == null) {
            return;
        }
        boolean ok =
                l.metrics().contains(s.by())
                        || l.dimensions().contains(s.by())
                        || (AnalysisLayout.PERIOD.equals(s.by()) && l.time().grain() != null);
        if (!ok) {
            fail("排序只能按已选的指标、维度或时间");
        }
    }

    /**
     * A saved layout trimmed to what the viewer can use now: metrics and dimensions they cannot see,
     * that were deleted, or that no longer fit together are removed, with what was removed.
     */
    public static LayoutQueries.FromQuery prune(AnalysisLayout l, SemanticModel m, Scope scope) {
        List<String> dropped = new ArrayList<>();
        List<String> metrics = new ArrayList<>();
        for (String key : l.metrics()) {
            Metric x = m.metric(key).orElse(null);
            boolean visible = x != null && SemanticSearch.visible(m, x.domain(), scope);
            if (x == null || !visible || AnalysisFields.live(m, x).isEmpty()) {
                // Name only what the viewer may see; a hidden metric is shown by its key.
                dropped.add("指标「" + (visible ? x.name() : key) + "」");
            } else {
                metrics.add(key);
            }
        }
        Set<String> keep = new HashSet<>();
        for (String d : unique(l)) {
            Dimension x = m.dimension(d).orElse(null);
            boolean visible = x != null && SemanticSearch.visible(m, x.domain(), scope);
            if (x == null || !visible || AnalysisFields.incompatible(m, metrics, d).isPresent()) {
                dropped.add("维度「" + (visible ? x.name() : d) + "」");
            } else {
                keep.add(d);
            }
        }
        List<String> rows = l.rows().stream().filter(keep::contains).toList();
        String column = l.column() != null && keep.contains(l.column()) ? l.column() : null;
        List<LayoutFilter> filters =
                l.filters().stream().filter(f -> keep.contains(f.dimension())).toList();
        List<LayoutCondition> conditions =
                l.conditions().stream().filter(c -> metrics.contains(c.metric())).toList();
        LayoutSort sort = l.sort();
        if (sort != null
                && !metrics.contains(sort.by())
                && !keep.contains(sort.by())
                && !AnalysisLayout.PERIOD.equals(sort.by())) {
            sort = null;
        }
        return new LayoutQueries.FromQuery(
                l.with(metrics, rows, column, filters, conditions, sort), dropped);
    }

    private static List<String> unique(AnalysisLayout l) {
        List<String> out = new ArrayList<>(l.dimensions());
        l.filters().stream()
                .map(LayoutFilter::dimension)
                .filter(d -> !out.contains(d))
                .forEach(out::add);
        return out;
    }

    private static void fail(String message) {
        throw new BiException(ErrorCode.INVALID_REQUEST, message);
    }
}
