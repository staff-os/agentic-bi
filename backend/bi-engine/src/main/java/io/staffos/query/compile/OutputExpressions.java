package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.compile.SemanticCompiler.BoundDim;
import io.staffos.query.compile.SemanticCompiler.BoundMetric;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.Derived;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.time.ResolvedTime;
import io.staffos.semantic.model.Enums.Additivity;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * SQL of every output column over the merged metric rows.
 *
 * @param columns expression by column name
 * @param source what the final SELECT reads: the merged rows, extended with window columns when a
 *     calculation needs all groups
 */
record OutputExpressions(Map<String, String> columns, String source) {
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{0,62}");

    /**
     * @param m name of the merged rows
     * @param detail false for the total row
     */
    static OutputExpressions of(
            SemanticQuery q,
            TimeSpec spec,
            ResolvedTime time,
            String m,
            List<BoundMetric> metrics,
            List<BoundDim> dims,
            @Nullable String grain,
            boolean detail,
            Dialect dialect) {
        Map<String, String> exprs = new LinkedHashMap<>();
        for (BoundDim d : dims) {
            exprs.put(d.column(), detail ? m + "." + d.column() : dialect.nullText(d.column()));
        }
        if (grain != null) {
            exprs.put("period", detail ? m + ".period" : dialect.nullDate());
        }
        Double fill = q.effectiveOptions().nullFill();
        for (BoundMetric bm : metrics) {
            String col = MetricBinding.value(bm, m, "");
            exprs.put(bm.column(), fill == null ? col : "COALESCE(" + col + ", " + fill + ")");
        }
        Map<String, String> windows = new TreeMap<>();
        // 没有分组时，各期之间互相比较，例如高于平均值的几天。
        boolean perPeriod = detail && grain != null && !dims.isEmpty();
        String groups =
                dims.stream().map(d -> m + "." + d.column()).collect(Collectors.joining(", "));
        if (detail) {
            streaks(q, time, grain);
        }
        String compared = spec.compare().size() == 1 ? "__prev_" + spec.compare().getFirst() : null;
        derived(
                q,
                time,
                m,
                metrics,
                new Rows(detail, detail && grain != null, perPeriod, groups, compared),
                exprs,
                windows);
        for (String c : spec.compare()) {
            for (BoundMetric bm : metrics) {
                String cur = MetricBinding.value(bm, m, "");
                String prev = MetricBinding.value(bm, m, "__prev_" + c);
                if (OutputColumns.usesDiff(bm)) {
                    exprs.put(bm.column() + "_" + c + "_diff", "(" + cur + " - " + prev + ")");
                } else {
                    exprs.put(bm.column() + "_" + c, "(" + cur + " / NULLIF(" + prev + ", 0) - 1)");
                }
                exprs.put(bm.column() + "_" + c + "_prev", prev);
            }
        }
        CalculationChanges.add(q, spec, m, metrics, exprs, windows);
        if (windows.isEmpty()) {
            return new OutputExpressions(exprs, m);
        }
        StringBuilder source = new StringBuilder("(SELECT " + m + ".*");
        windows.forEach((name, sql) -> source.append(", ").append(sql).append(" AS ").append(name));
        return new OutputExpressions(exprs, source + " FROM " + m + ") " + m);
    }

    /**
     * What the calculations run over.
     *
     * @param detail false for the total row
     * @param byPeriod whether there is a row per period
     * @param perPeriod whether groups are compared within each period
     * @param groups the group columns, separated by commas
     * @param compared suffix of the compared period's values, or null
     */
    private record Rows(
            boolean detail,
            boolean byPeriod,
            boolean perPeriod,
            String groups,
            @Nullable String compared) {}

    /** 连续 N 期变化需要恰好 N+1 个完整周期。缺一期的分组取不到最早一期的值，不会被误判。 */
    private static void streaks(SemanticQuery q, ResolvedTime time, @Nullable String grain) {
        for (Derived d : q.derived()) {
            Calculation c = Ratio.matches(d.expr()) ? null : Calculation.parse(d.expr());
            if (c == null || !c.kind().streak()) {
                continue;
            }
            if (time.only() != null) {
                throw new BiException(ErrorCode.INVALID_QUERY, "连续变化按完整周期比较，不能只看工作日或节假日");
            }
            java.time.LocalDate end = time.end().plusDays(1);
            java.time.LocalDate start =
                    switch (String.valueOf(grain)) {
                        case "day" -> end.minusDays(c.periods() + 1L);
                        case "week" -> end.minusWeeks(c.periods() + 1L);
                        case "month" -> end.minusMonths(c.periods() + 1L);
                        case "quarter" -> end.minusMonths(3L * (c.periods() + 1));
                        default -> end;
                    };
            boolean whole =
                    switch (String.valueOf(grain)) {
                        case "month" -> end.getDayOfMonth() == 1;
                        case "quarter" -> end.getDayOfMonth() == 1 && end.getMonthValue() % 3 == 1;
                        case "week" -> end.getDayOfWeek() == java.time.DayOfWeek.MONDAY;
                        default -> true;
                    };
            if (!whole || !start.equals(time.start()) || start.equals(end)) {
                throw new BiException(
                        ErrorCode.INVALID_QUERY,
                        "连续 " + c.periods() + " 期变化需要恰好 " + (c.periods() + 1) + " 个完整周期");
            }
        }
    }

    private static void derived(
            SemanticQuery q,
            ResolvedTime time,
            String m,
            List<BoundMetric> metrics,
            Rows rows,
            Map<String, String> exprs,
            Map<String, String> windows) {
        Map<String, String> all = metricNames(metrics);
        Map<String, String> atomic = new LinkedHashMap<>(all);
        metrics.stream()
                .filter(bm -> bm.caliber().isComposite())
                .forEach(bm -> atomic.values().removeIf(bm.column()::equals));
        for (Derived d : q.derived()) {
            if (!NAME.matcher(d.name()).matches() || exprs.containsKey(d.name())) {
                throw new BiException(
                        ErrorCode.INVALID_QUERY,
                        "derived name " + d.name() + " is invalid or taken");
            }
            Ratio ratio = Ratio.parse(d.expr(), metrics);
            if (ratio != null) {
                exprs.put(d.name(), ratio.sql(m, ""));
                continue;
            }
            Calculation c = Calculation.parse(d.expr());
            if (c == null) {
                exprs.put(d.name(), new ExpressionCompiler(d.expr(), atomic, m).compile());
                continue;
            }
            BoundMetric bm = metric(c.metric(), metrics);
            check(c, bm, rows.byPeriod());
            if (c.kind().streak()) {
                if (!rows.detail()) {
                    // 合计行没有前后各期可比。
                    exprs.put(d.name(), "0");
                    continue;
                }
                windows.putAll(
                        c.windows(
                                MetricBinding.value(bm, m, ""),
                                rows.groups().isEmpty() ? "" : "PARTITION BY " + rows.groups(),
                                bm.column()));
            }
            String value = MetricBinding.value(bm, m, "");
            if (!c.kind().streak()) {
                windows.putAll(
                        c.windows(
                                value,
                                rows.perPeriod() ? "PARTITION BY " + m + ".period" : "",
                                bm.column()));
            }
            long days = Math.max(1, time.period().days());
            exprs.put(d.name(), c.sql(value, m, bm.column(), days, than(c, bm, m, rows)));
        }
    }

    private static String than(Calculation c, BoundMetric bm, String m, Rows rows) {
        if (c.kind() != Calculation.Kind.DELTA) {
            return "";
        }
        String compared = rows.compared();
        if (compared == null) {
            throw new BiException(ErrorCode.INVALID_QUERY, "变化量需要且只能指定一种对比方式");
        }
        return MetricBinding.value(bm, m, compared);
    }

    /** The metric a calculation is over, by key or display name. */
    static BoundMetric metric(String name, List<BoundMetric> metrics) {
        return metrics.stream()
                .filter(bm -> bm.column().equals(name) || bm.label().equals(name))
                .findFirst()
                .orElseThrow(() ->
                        new BiException(
                                ErrorCode.INVALID_QUERY,
                                "derived: '" + name + "' is not a metric of this query"));
    }

    /** 比率不能相加，占比、日均和平均值对它没有意义；期末值沿时间也不能相加。 */
    private static void check(Calculation c, BoundMetric bm, boolean byPeriod) {
        Additivity a = bm.caliber().additivity();
        boolean sums =
                !bm.caliber().isComposite()
                        && !bm.caliber().isRatio()
                        && a != Additivity.NON_ADDITIVE;
        boolean ok =
                switch (c.kind()) {
                    case SHARE, VS_AVERAGE -> sums;
                    case DAILY -> sums && a == Additivity.ADDITIVE;
                    case RANK_TOP, RANK_BOTTOM, FALLS, RISES, DELTA -> true;
                };
        if (!ok) {
            throw new BiException(
                    ErrorCode.INVALID_QUERY,
                    bm.label() + "不能相加，不能计算" + c.label(""),
                    Map.of("metric", bm.metric().key()));
        }
        if (byPeriod && c.kind() == Calculation.Kind.DAILY) {
            throw new BiException(ErrorCode.INVALID_QUERY, "日均值按整段时间计算，不能再按时间拆分");
        }
    }

    /** 占比、平均值和排名取决于能看到哪些分组，提醒用户比较的范围。 */
    static void warn(SemanticQuery q, List<String> warnings) {
        boolean across =
                q.derived().stream()
                        .filter(d -> !Ratio.matches(d.expr()))
                        .map(d -> Calculation.parse(d.expr()))
                        .anyMatch(c -> c != null && c.kind().acrossGroups());
        if (across) {
            warnings.add("占比、平均值和排名按当前筛选条件和你有权查看的数据计算");
        }
    }

    /** 工作日和节假日的天数每期不同，合计值的对比会受影响。 */
    static void warnDays(TimeSpec spec, ResolvedTime time, List<String> warnings) {
        TimeSpec.TimeRange range = spec.range();
        boolean holiday = range != null && range.lastYear() != null;
        long days = time.period().days();
        time.compare()
                .forEach((compare, p) -> {
                    if ((time.only() != null || holiday && "yoy".equals(compare))
                            && p.days() != days) {
                        warnings.add("本期 " + days + " 天，对比期 " + p.days() + " 天，天数不同会影响合计值的对比");
                    }
                });
    }

    /** Metric names usable in expressions: column keys and display aliases. */
    static Map<String, String> metricNames(List<BoundMetric> metrics) {
        Map<String, String> names = new LinkedHashMap<>();
        for (BoundMetric bm : metrics) {
            names.put(bm.column(), bm.column());
            names.put(bm.label(), bm.column());
        }
        return names;
    }
}
