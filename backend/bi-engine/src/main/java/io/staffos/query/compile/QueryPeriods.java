package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.compile.SemanticCompiler.BoundMetric;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** 在权限、口径与依赖指标绑定之后决定统计范围。不靠指标名称或业务词猜测。 */
public final class QueryPeriods {
    public enum Period {
        TODAY("今天"),
        YESTERDAY("昨天"),
        THIS_WEEK("本周至今"),
        LAST_WEEK("上一个完整周"),
        THIS_MONTH("本月至今"),
        LAST_MONTH("上一个完整月"),
        THIS_QUARTER("本季度至今"),
        LAST_QUARTER("上一个完整季度"),
        YTD("本年至今"),
        LAST_YEAR("上一个完整年度"),
        ASK("需指定时间");

        private final String label;

        Period(String label) {
            this.label = label;
        }

        TimeRange range() {
            return TimeRange.relative(name().toLowerCase(Locale.ROOT), null);
        }
    }

    private final Map<String, Map<String, Period>> byTenant;
    private final Map<String, Integer> recentDays;

    public QueryPeriods(Map<String, Map<String, Period>> byTenant) {
        this(byTenant, Map.of());
    }

    /** 可为滚动经营的租户声明含业务今天的窗口，不改变用户显式指定的近 N 天。 */
    public QueryPeriods(
            Map<String, Map<String, Period>> byTenant, Map<String, Integer> recentDays) {
        if (recentDays.values().stream().anyMatch(days -> days < 1 || days > 366)) {
            throw new IllegalArgumentException("滚动经营窗口需为 1 到 366 天");
        }
        this.recentDays = Map.copyOf(recentDays);
        this.byTenant =
                byTenant.entrySet().stream()
                        .collect(
                                Collectors.toUnmodifiableMap(
                                        Map.Entry::getKey, e -> Map.copyOf(e.getValue())));
    }

    static BiException missing(String reason) {
        return new BiException(
                ErrorCode.INVALID_QUERY,
                reason + "，请明确时间范围，例如上周或本月。",
                Map.of("reason", "TIME_RANGE_REQUIRED"));
    }

    /** 只有最新快照保留空范围，实际日期由本次受权 SQL 返回。 */
    TimeSpec choose(
            String tenant,
            io.staffos.query.time.TimeResolver clock,
            SemanticQuery query,
            MetricBinding.Bound bound,
            Map<String, Dataset> datasets,
            List<String> warnings) {
        var time = query.time();
        if (time == null) {
            time = new TimeSpec(null, null, null, List.of(), null, null);
        }
        var metrics = bound.computed();
        if (time.allRecords()) {
            ProjectedMeasure.checkHistory(query, metrics);
            return time;
        }
        var first = metrics.getFirst().dataset();
        if (first.questionFile()) {
            return file(time, first, warnings);
        }
        if (time.range() != null) {
            return time;
        }
        if (time.days() != null) {
            throw missing("需要确定在哪段日期内筛选工作日或节假日");
        }
        boolean snapshots = metrics.stream().anyMatch(QueryPeriods::snapshot);
        if (snapshots && !metrics.stream().allMatch(QueryPeriods::snapshot)) {
            throw missing("期间发生额与期末快照需要共同的统计区间");
        }
        var configured = policies(tenant, bound);
        if (configured.contains(Period.ASK)) {
            throw missing("所选指标要求指定统计周期");
        }
        if (configured.size() > 1) {
            throw missing("所选指标的默认周期不一致");
        }
        if (!time.compare().isEmpty()) {
            return comparison(time, warnings);
        }
        var grain = time.grain();
        if (grain != null && !query.detailRows()) {
            return trend(time, grain, clock, warnings);
        }
        if (!configured.isEmpty()) {
            var period = configured.iterator().next();
            return inferred(time, period.range(), "按指标设置，" + period.label, warnings);
        }
        if (snapshots) {
            checkSnapshot(metrics, datasets, time, query);
            warnings.add("默认时间：最新可用快照，按当前权限和筛选条件取同一天");
            return time;
        }
        return ordinary(tenant, clock, time, metrics, warnings);
    }

    private TimeSpec ordinary(
            String tenant,
            io.staffos.query.time.TimeResolver clock,
            TimeSpec time,
            List<BoundMetric> metrics,
            List<String> warnings) {
        Integer days = recentDays.get(tenant);
        if (days != null) {
            var end = clock.today(time.timezone());
            return inferred(
                    time,
                    TimeRange.absolute(end.minusDays(days - 1L), end),
                    "按租户设置，含今天的 " + days + " 天",
                    warnings);
        }
        if (metrics.stream().anyMatch(QueryPeriods::unclassified)) {
            throw missing("所选指标没有可确定的默认统计周期");
        }
        return inferred(time, Period.THIS_MONTH.range(), "本月至今，按业务时区统计", warnings);
    }

    static SemanticQuery effective(SemanticQuery query, TimeSpec time) {
        return time.range() == null || time.allRecords() || time.equals(query.time())
                ? query
                : query.withTime(time);
    }

    private static boolean snapshot(BoundMetric metric) {
        return metric.caliber().additivity() == Additivity.SEMI_ADDITIVE;
    }

    private static boolean unclassified(BoundMetric metric) {
        var c = metric.caliber();
        var a = c.aggregation();
        return !c.isRatio()
                && c.additivity() == Additivity.NON_ADDITIVE
                && (a == null || a.fn() != AggFunction.COUNT_DISTINCT);
    }

    private Set<Period> policies(String tenant, MetricBinding.Bound bound) {
        var rules = byTenant.getOrDefault(tenant, Map.of());
        Set<Period> periods = new LinkedHashSet<>();
        if (!rules.isEmpty()) {
            for (var metric : bound.visible()) {
                var policy = rules.get(metric.metric().key());
                if (policy != null) {
                    periods.add(policy);
                }
            }
            for (var metric : bound.computed()) {
                var policy = rules.get(metric.metric().key());
                if (policy != null) {
                    periods.add(policy);
                }
            }
        }
        return periods;
    }

    private static void checkSnapshot(
            List<BoundMetric> metrics,
            Map<String, Dataset> datasets,
            TimeSpec time,
            SemanticQuery q) {
        var first = metrics.getFirst().caliber();
        if (datasets.size() != 1
                || q.detailRows()
                || time.field() != null && !first.timeField().equals(time.field())
                || metrics.stream()
                        .anyMatch(m ->
                                !first.timeField().equals(m.caliber().timeField())
                                        || !first.filters().equals(m.caliber().filters())
                                        || m.caliber().aggregation() == null)) {
            throw missing("多个快照没有可共用的日期或筛选口径");
        }
    }

    private static TimeSpec file(TimeSpec time, Dataset file, List<String> warnings) {
        if (time.range() == null
                && time.grain() == null
                && time.compare().isEmpty()
                && time.field() == null
                && time.days() == null) {
            warnings.add("未指定日期，统计文件全部记录");
            return new TimeSpec(
                    null, null, TimeRange.relative("all_records", null), List.of(), null, null);
        }
        if (file.timeField().isEmpty()) {
            throw new BiException(ErrorCode.INVALID_QUERY, "文件没有指定日期列，请去掉时间条件或重新上传并选择日期列");
        }
        if (time.range() == null) {
            throw missing("文件分期和比较需要指定日期");
        }
        return time;
    }

    private static TimeSpec trend(
            TimeSpec spec,
            String grain,
            io.staffos.query.time.TimeResolver clock,
            List<String> warnings) {
        return switch (grain) {
            case "day" ->
                    inferred(spec, TimeRange.relative("last_n_days", 14), "最近 14 个完整日", warnings);
            case "week" ->
                    inferred(spec, TimeRange.relative("last_n_weeks", 8), "最近 8 个完整周", warnings);
            case "month" ->
                    inferred(spec, TimeRange.relative("last_n_months", 12), "最近 12 个完整月", warnings);
            case "quarter" -> inferred(spec, Period.LAST_YEAR.range(), "上一个完整年度，按季度展开", warnings);
            case "year" -> {
                var last =
                        clock.resolve(
                                new TimeSpec(
                                        null,
                                        null,
                                        Period.LAST_YEAR.range(),
                                        List.of(),
                                        spec.timezone(),
                                        spec.calendar()));
                yield inferred(
                        spec,
                        TimeRange.absolute(last.start().minusYears(2), last.end()),
                        "最近 3 个完整年度",
                        warnings);
            }
            default -> throw missing("该趋势需要起止日期");
        };
    }

    private static TimeSpec comparison(TimeSpec spec, List<String> warnings) {
        var kinds = new LinkedHashSet<>(spec.compare());
        if (kinds.size() > 1) {
            kinds.remove("yoy");
        }
        if (kinds.size() != 1 || spec.grain() != null) {
            throw missing("无法确定比较的主周期");
        }
        var period =
                switch (kinds.iterator().next()) {
                    case "dod" -> Period.YESTERDAY;
                    case "wow" -> Period.LAST_WEEK;
                    case "mom", "yoy" -> Period.LAST_MONTH;
                    default -> throw missing("等长对比需要先明确本期");
                };
        return inferred(spec, period.range(), period.label + "作为比较本期", warnings);
    }

    private static TimeSpec inferred(
            TimeSpec t, TimeRange range, String reason, List<String> warnings) {
        warnings.add("默认时间：" + reason);
        return new TimeSpec(
                t.field(), t.grain(), range, t.compare(), t.timezone(), t.calendar(), t.days());
    }
}
