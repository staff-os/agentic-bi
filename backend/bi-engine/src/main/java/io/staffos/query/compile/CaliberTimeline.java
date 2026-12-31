package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.TableFamily;
import io.staffos.semantic.model.TimePartitionBinding;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * 两类按业务日期的切换：
 *
 * <ul>
 *   <li>口径：取数始终整段使用同一个口径，这里只判断查询日期是否跨过口径切换日，并生成提示。
 *   <li>底表：按查询日期选择 {@link TableFamily} 中的物理表，跨段时用 {@code UNION ALL} 合并，每段只读取自己的日期。
 * </ul>
 */
public final class CaliberTimeline {

    private CaliberTimeline() {}

    /**
     * 时间线上的一段口径。
     *
     * @param effectiveFrom 首日；最早一段为空，表示切换日之前的全部日期
     * @param effectiveTo 末日，由后一段的首日推算；当前口径为空
     */
    public record CaliberSegment(
            String caliberId,
            int version,
            String dataset,
            @Nullable LocalDate effectiveFrom,
            @Nullable LocalDate effectiveTo,
            String scenario) {

        boolean overlaps(LocalDate start, LocalDate end) {
            LocalDate from = effectiveFrom;
            LocalDate to = effectiveTo;
            return (from == null || !end.isBefore(from)) && (to == null || !start.isAfter(to));
        }
    }

    public record TimelineAnalysis(
            String metricKey,
            List<Period> periods,
            List<CaliberSegment> segments,
            boolean crossedSwitchBoundary,
            String notice) {
        public TimelineAnalysis {
            periods = List.copyOf(periods);
            segments = List.copyOf(segments);
        }
    }

    /**
     * 指标口径的时间线，从早到晚。
     *
     * <p>从当前口径沿替换关系向前追溯，回滚后不再使用的版本不会出现。没有生效日期的版本不知道从哪天开始适用，作为时间线的起点，更早的版本不再列出。后一版的生效日期不晚于前一版，或两版计算方式相同时，前一版已被完全取代。
     */
    public static List<CaliberSegment> timeline(SemanticModel model, String metricKey) {
        List<CaliberSegment> out = new ArrayList<>();
        MetricCaliber version =
                model.metric(metricKey)
                        .map(m -> m.defaultCaliber())
                        .flatMap(model::caliber)
                        .orElse(null);
        LocalDate end = null;
        while (version != null) {
            LocalDate from = version.effectiveFrom();
            MetricCaliber before = from == null ? null : replacedBefore(model, version, from);
            // 最早一段之前没有别的口径，更早的日期也按它计算。
            out.addFirst(segment(version, before == null ? null : from, end));
            end = before == null || from == null ? null : from.minusDays(1);
            version = before;
        }
        return List.copyOf(out);
    }

    private static CaliberSegment segment(
            MetricCaliber c, @Nullable LocalDate from, @Nullable LocalDate to) {
        return new CaliberSegment(
                c.id(),
                c.version(),
                c.dataset() == null ? "" : c.dataset(),
                from,
                to,
                c.scenario() == null ? "" : c.scenario());
    }

    /** {@code from} 之前实际适用的上一个口径。 */
    private static @Nullable MetricCaliber replacedBefore(
            SemanticModel model, MetricCaliber version, LocalDate from) {
        MetricCaliber previous = predecessor(model, version);
        while (previous != null) {
            LocalDate start = previous.effectiveFrom();
            MetricCaliber earlier = predecessor(model, previous);
            boolean replaced = start != null && !start.isBefore(from) && earlier != null;
            // 平台中计算方式不变的新版本只用来更正日期。
            replaced |=
                    version.replaces() != null
                            && previous.contentSignature().equals(version.contentSignature());
            if (!replaced) {
                return previous;
            }
            previous = earlier;
        }
        return null;
    }

    /** 批准时记录的被替换版本；部署目录中的版本没有记录，取版本号更小的最近一个。 */
    private static @Nullable MetricCaliber predecessor(SemanticModel model, MetricCaliber version) {
        String replaces = version.replaces();
        return model.calibersOf(version.metric()).stream()
                .filter(c -> c.version() < version.version())
                .filter(c ->
                        c.status() == CaliberStatus.ACTIVE || c.status() == CaliberStatus.RETIRED)
                .filter(c -> replaces == null || c.id().equals(replaces))
                .reduce((a, b) -> a.version() > b.version() ? a : b)
                .orElse(null);
    }

    /** 单个查询区间是否跨过口径切换日，按当前口径取数。 */
    public static TimelineAnalysis analyze(
            SemanticModel model, String metricKey, LocalDate queryStart, LocalDate queryEnd) {
        String used = model.metric(metricKey).map(m -> m.defaultCaliber()).orElse(null);
        return analyze(model, metricKey, used, List.of(new Period(queryStart, queryEnd)));
    }

    /**
     * 判断查询读取的日期是否落在不同口径的适用期。对比期与本期分属两个口径时同样提示。
     *
     * @param usedCaliber 本次取数使用的口径，写入提示
     * @param periods 本期和各对比期
     */
    static TimelineAnalysis analyze(
            SemanticModel model,
            String metricKey,
            @Nullable String usedCaliber,
            List<Period> periods) {
        List<CaliberSegment> covered =
                timeline(model, metricKey).stream()
                        .filter(s -> periods.stream().anyMatch(p -> s.overlaps(p.start(), p.end())))
                        .toList();
        if (covered.size() <= 1) {
            return new TimelineAnalysis(metricKey, periods, covered, false, "");
        }
        String name = model.metric(metricKey).map(m -> m.name()).orElse(metricKey);
        String chain =
                covered.stream().map(CaliberSegment::caliberId).collect(Collectors.joining(" → "));
        String cutovers =
                covered.stream()
                        .skip(1)
                        .map(s -> String.valueOf(s.effectiveFrom()))
                        .collect(Collectors.joining("、"));
        String range =
                periods.stream()
                        .map(p -> p.start() + "~" + p.end())
                        .collect(Collectors.joining("、"));
        String notice =
                "指标「"
                        + name
                        + "」在查询区间 "
                        + range
                        + " 跨越口径切换日 "
                        + cutovers
                        + "（"
                        + chain
                        + "），本次各日期统一按 "
                        + (usedCaliber == null ? "当前口径" : usedCaliber)
                        + " 计算，与切换前发布的数字对比时请核对口径差异。";
        return new TimelineAnalysis(metricKey, periods, covered, true, notice);
    }

    // ---------------------------------------------------------------- 分段底表

    /**
     * 数据集底表的 FROM 片段，不含别名。
     *
     * @param text 片段文本
     * @param params 按顺序绑定的日期参数
     */
    public record BaseSource(String text, List<Object> params) {
        public BaseSource {
            params = List.copyOf(params);
        }
    }

    /**
     * 读取全部日期的底表片段，用于预览、检查等没有时间范围的查询。日期为空的记录不属于任何一段，不会读取。
     *
     * @param usedIn 使用底表别名的 SQL 文本，据此确定需要的列
     */
    public static BaseSource baseSource(Dataset ds, String usedIn, Dialect dialect) {
        Set<String> cols = columnsRead(ds, usedIn);
        for (var ff : ds.baseFilters()) {
            ds.field(ff.field())
                    .filter(f -> !f.calculated() && ds.baseAlias().equals(f.alias()))
                    .map(CaliberTimeline::column)
                    .ifPresent(c -> cols.add(c.toLowerCase(Locale.ROOT)));
        }
        Sql sql = resolveTableFamilySource(ds, null, cols, dialect);
        return new BaseSource(sql.text(), sql.params());
    }

    /** 单个关联表的 FROM 片段，含来源表级默认过滤下推，供建模预览复用。 */
    public static BaseSource joinSource(Dataset ds, Dataset.Join join, Dialect dialect) {
        Sql sql = BaseTables.joinSource(ds, join, dialect);
        return new BaseSource(sql.text(), sql.params());
    }

    /**
     * 按时间范围选择底表。命中一段时直接返回表名；命中多段时合并，每段加上自己的日期条件，因此同一天只会来自一张表。没有配置分段的数据集返回原来的底表。
     * 若主表声明了 {@code baseFilters}，自动下推至 JOIN 前的单表子查询 {@code WHERE} 中。
     *
     * @param period 主时间字段的查询范围；为空时读取全部分段
     * @param columns 需要的底表列
     */
    static Sql resolveTableFamilySource(
            Dataset ds, @Nullable Period period, Collection<String> columns, Dialect dialect) {
        TableFamily family = ds.family();
        if (family == null) {
            return wrapBaseFilters(ds, ds.fromSource(), dialect);
        }
        List<TimePartitionBinding> active =
                period == null
                        ? family.segments()
                        : family.overlapping(period.start(), period.end());
        if (active.isEmpty()) {
            throw new IllegalArgumentException("数据集 " + ds.key() + " 在查询日期内没有对应的底表");
        }
        if (period != null && active.size() == 1) {
            return wrapBaseFilters(ds, active.getFirst().targetTable(), dialect);
        }
        DatasetField time = ds.field(ds.timeField()).orElseThrow();
        String day = dialect.identifier(column(time));
        Set<String> read = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        read.addAll(columns);
        if (read.isEmpty()) {
            read.add(column(time));
        }
        Sql sql = new Sql().add("(");
        for (int i = 0; i < active.size(); i++) {
            TimePartitionBinding b = active.get(i);
            LocalDate from = b.effectiveFrom();
            LocalDate to = b.effectiveTo();
            if (period != null) {
                from = from == null || from.isBefore(period.start()) ? period.start() : from;
                to = to == null || to.isAfter(period.end()) ? period.end() : to;
            }
            Sql extra = BaseTables.tableFilters(ds, ds.baseAlias(), ds.baseFilters(), dialect);
            sql.add(i == 0 ? "" : " UNION ALL ")
                    .add("SELECT ")
                    .add(
                            read.stream()
                                    .map(c ->
                                            dialect.identifier(c)
                                                    + " AS "
                                                    + c.toLowerCase(Locale.ROOT))
                                    .collect(Collectors.joining(", ")))
                    .add(" FROM " + dialect.identifier(b.targetTable()))
                    .add(" WHERE ")
                    .add(TimeColumn.within(time, day, from, to, dialect));
            if (!extra.text().isEmpty()) {
                sql.add(" AND (").add(extra).add(")");
            }
        }
        return sql.add(")");
    }

    private static Sql wrapBaseFilters(Dataset ds, String source, Dialect dialect) {
        if (ds.baseFilters().isEmpty()) {
            return new Sql().add(source);
        }
        Sql extra = BaseTables.tableFilters(ds, ds.baseAlias(), ds.baseFilters(), dialect);
        if (extra.text().isEmpty()) {
            return new Sql().add(source);
        }
        String aliased = source.strip().startsWith("(") ? source + " bi_bf_src" : source;
        return new Sql().add("(SELECT * FROM ").add(aliased).add(" WHERE ").add(extra).add(")");
    }

    /** 查询日期缺少底表时明确拒绝，不返回偏小的结果。 */
    static void requireCovered(Dataset ds, Period period, String label) {
        TableFamily family = ds.family();
        if (family == null) {
            return;
        }
        List<String> missing = family.uncovered(period.start(), period.end());
        if (!missing.isEmpty()) {
            throw new BiException(
                    ErrorCode.INVALID_QUERY,
                    "数据集「"
                            + ds.name()
                            + "」没有配置 "
                            + String.join("、", missing)
                            + " 的底表，"
                            + label
                            + " "
                            + period.start()
                            + "~"
                            + period.end()
                            + " 的结果会不完整。请调整时间范围，或在数据集建模中补充分段",
                    Map.of("dataset", ds.key(), "missing", missing));
        }
    }

    /** 这个时间字段是否就是分段底表的切换字段。 */
    static boolean switchesOn(Dataset ds, DatasetField time) {
        return ds.family() != null
                && ds.field(ds.timeField()).filter(f -> f.expr().equals(time.expr())).isPresent();
    }

    /** SQL 文本中通过底表别名读取的列。只返回分段配置中登记过的列，文本常量里的相似内容最多多取一列。 */
    static Set<String> columnsRead(Dataset ds, String sql) {
        Set<String> out = new TreeSet<>();
        TableFamily family = ds.family();
        if (family == null) {
            return out;
        }
        Matcher m =
                Pattern.compile(
                                "(?<![A-Za-z0-9_])"
                                        + Pattern.quote(ds.baseAlias())
                                        + "\\.([A-Za-z_][A-Za-z0-9_]*)",
                                Pattern.CASE_INSENSITIVE)
                        .matcher(sql);
        while (m.find()) {
            if (family.reads(m.group(1))) {
                out.add(m.group(1).toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    private static String column(DatasetField f) {
        return f.expr().substring(f.expr().indexOf('.') + 1);
    }
}
