package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.acl.RowFilter;
import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.semantic.model.ConversionSpec;
import io.staffos.semantic.model.ConversionSpec.CalcMode;
import io.staffos.semantic.model.ConversionSpec.MatchMode;
import io.staffos.semantic.model.ConversionSpec.WindowType;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * 漏斗转化指标（{@link ConversionSpec}）确定性编译器。
 *
 * <p>基于双 CTE（{@code bi_base} 与 {@code bi_conv}）分别下推时间区间、数据集默认过滤与行级权限，再按共用维度或已发布本体关系键在指定时间窗口内做去重转化计数/转化率计算，
 * 从根源避免多表直连导致的笛卡尔积放大。
 */
public final class ConversionCompiler {
    private ConversionCompiler() {}

    public record Input(String dataset, String timeField, Period period) {}

    public record CompiledConversion(
            String sql, List<Object> params, Input base, Input conversion) {
        public CompiledConversion {
            params = List.copyOf(params);
        }

        public String baseDataset() {
            return base.dataset();
        }

        public String conversionDataset() {
            return conversion.dataset();
        }

        static Sql sqlOr(
                @Nullable CompiledConversion conv, java.util.function.Supplier<Sql> fallback) {
            return conv != null ? Sql.of(conv.sql(), conv.params()) : fallback.get();
        }
    }

    static @Nullable CompiledConversion tryCompile(
            SemanticCompiler.Ctx ctx,
            List<SemanticCompiler.BoundMetric> metrics,
            List<SemanticCompiler.BoundDim> dims,
            PermissionEngine permissions) {
        if (metrics.stream().noneMatch(m -> m.caliber().isConversion())) {
            return null;
        }
        if (metrics.size() != 1
                || !dims.isEmpty()
                || ctx.grain() != null
                || ctx.spec().field() != null
                || !ctx.spec().compare().isEmpty()
                || ctx.query().filters() != null
                || !ctx.query().derived().isEmpty()
                || ctx.query().having() != null
                || ctx.query().detailRows()) {
            throw new BiException(
                    ErrorCode.INVALID_QUERY,
                    "转化指标需单独查询且暂不支持附加筛选、维度拆解、时间粒度/时间字段覆盖、同环比对比、派生列、HAVING 或明细行模式");
        }
        return compile(
                ctx.model(),
                ctx.scope(),
                metrics.getFirst().caliber(),
                ctx.time().period(),
                permissions,
                ctx.dialect());
    }

    public static CompiledConversion compile(
            SemanticModel model,
            Scope scope,
            MetricCaliber caliber,
            Period period,
            PermissionEngine permissions,
            Dialect dialect) {
        ConversionSpec spec = caliber.conversion();
        if (spec == null) {
            throw new BiException(ErrorCode.INVALID_QUERY, "指标口径未配置转化定义");
        }
        if (!caliber.filters().isEmpty()) {
            throw new BiException(ErrorCode.INVALID_QUERY, "转化指标暂不支持在转化口径上附加过滤条件，请在基准或目标原子指标上配置");
        }
        Metric baseMetric = requireMetric(model, scope, spec.baseMetric());
        Metric convMetric = requireMetric(model, scope, spec.conversionMetric());
        MetricCaliber baseCal = requireCaliber(model, baseMetric);
        MetricCaliber convCal = requireCaliber(model, convMetric);
        Dataset baseDs = model.dataset(baseCal.dataset()).orElseThrow();
        Dataset convDs = model.dataset(convCal.dataset()).orElseThrow();

        if (!baseDs.dataSource().equals(convDs.dataSource())) {
            throw new BiException(
                    ErrorCode.INVALID_QUERY,
                    "转化指标的基准与转化指标必须位于同一数据源（"
                            + baseDs.dataSource()
                            + " vs "
                            + convDs.dataSource()
                            + "）");
        }

        DatasetField baseJoinField;
        DatasetField convJoinField;
        if (spec.mode() == MatchMode.ENTITY) {
            String entityRelId = spec.entityRelationId();
            OntologyAsset rel =
                    entityRelId == null ? null : model.ontologyAsset(entityRelId).orElse(null);
            var relationSpec = rel == null ? null : rel.relation();
            if (rel == null
                    || rel.kind() != OntologyAsset.Kind.RELATION
                    || relationSpec == null
                    || relationSpec.keyPairs().isEmpty()) {
                throw new BiException(ErrorCode.INVALID_QUERY, "ENTITY 模式转化指标必须引用已发布且包含键对的本体关系");
            }
            if (relationSpec.keyPairs().size() != 1) {
                throw new BiException(ErrorCode.INVALID_QUERY, "ENTITY 模式转化指标暂不支持多字段复合键关系");
            }
            verifyRelationEndpoints(model, relationSpec, baseDs, convDs);
            var pair = relationSpec.keyPairs().getFirst();
            baseJoinField = requireField(baseDs, pair.from());
            convJoinField = requireField(convDs, pair.to());
        } else {
            String joinDim = spec.joinDimension();
            if (joinDim == null || joinDim.isBlank()) {
                throw new BiException(ErrorCode.INVALID_QUERY, "DIMENSION 模式转化指标必须指定关联维度");
            }
            baseJoinField =
                    baseDs.fieldForDimension(joinDim)
                            .or(() -> baseDs.field(joinDim))
                            .orElseThrow(() ->
                                    new BiException(
                                            ErrorCode.INCOMPATIBLE_GRAIN,
                                            "基准数据集 " + baseDs.key() + " 缺少转化关联维度 " + joinDim));
            convJoinField =
                    convDs.fieldForDimension(joinDim)
                            .or(() -> convDs.field(joinDim))
                            .orElseThrow(() ->
                                    new BiException(
                                            ErrorCode.INCOMPATIBLE_GRAIN,
                                            "转化数据集 " + convDs.key() + " 缺少转化关联维度 " + joinDim));
        }

        permissions.requireField(baseDs, baseJoinField, scope);
        permissions.requireField(convDs, convJoinField, scope);

        DatasetField baseTime = SemanticCompiler.timeField(baseDs, baseCal.timeField());
        DatasetField convTime = SemanticCompiler.timeField(convDs, convCal.timeField());
        Period convPeriod =
                new Period(
                        period.start(),
                        shiftEnd(period.end(), spec.windowValue(), spec.windowUnit()));

        Sql baseCte =
                cteSql(
                        model,
                        scope,
                        baseDs,
                        baseCal,
                        baseJoinField,
                        baseTime,
                        period,
                        permissions,
                        dialect);
        Sql convCte =
                cteSql(
                        model,
                        scope,
                        convDs,
                        convCal,
                        convJoinField,
                        convTime,
                        convPeriod,
                        permissions,
                        dialect);

        Sql sql =
                new Sql()
                        .add("WITH bi_base AS (")
                        .add(baseCte)
                        .add("), bi_conv AS (")
                        .add(convCte)
                        .add(") SELECT ");
        if (spec.calc() == CalcMode.COUNT) {
            sql.add("COUNT(DISTINCT c.bi_conv_key) AS ").add(dialect.identifier(caliber.metric()));
        } else {
            sql.add("CAST(COUNT(DISTINCT c.bi_conv_key) AS ")
                    .add(dialect.doubleType())
                    .add(") / NULLIF(CAST(COUNT(DISTINCT b.bi_conv_key) AS ")
                    .add(dialect.doubleType())
                    .add("), 0) AS ")
                    .add(dialect.identifier(caliber.metric()));
        }
        sql.add(" FROM bi_base b LEFT JOIN bi_conv c ON b.bi_conv_key = c.bi_conv_key AND ");
        if (spec.windowType() == WindowType.OFFSET) {
            sql.add("c.bi_conv_ts = ")
                    .add(dateAdd("b.bi_conv_ts", spec.windowValue(), spec.windowUnit(), dialect));
        } else {
            sql.add("c.bi_conv_ts >= b.bi_conv_ts AND c.bi_conv_ts <= ")
                    .add(dateAdd("b.bi_conv_ts", spec.windowValue(), spec.windowUnit(), dialect));
        }
        return new CompiledConversion(
                sql.text(),
                sql.params(),
                new Input(baseDs.key(), baseTime.key(), period),
                new Input(convDs.key(), convTime.key(), convPeriod));
    }

    private static Sql cteSql(
            SemanticModel model,
            Scope scope,
            Dataset ds,
            MetricCaliber cal,
            DatasetField joinField,
            DatasetField timeField,
            Period period,
            PermissionEngine permissions,
            Dialect dialect) {
        Set<String> aliases = new LinkedHashSet<>();
        aliases.addAll(joinField.uses());
        aliases.addAll(timeField.uses());
        Sql where =
                new Sql()
                        .add(" WHERE ")
                        .add(TimeColumn.inPeriod(timeField, timeField.expr(), period, dialect));
        var agg = cal.aggregation();
        if (agg != null && !agg.field().isBlank() && !"*".equals(agg.field())) {
            DatasetField aggField = ds.field(agg.field()).orElseThrow();
            permissions.requireField(ds, aggField, scope);
            aliases.addAll(aggField.uses());
            where.add(" AND " + aggField.expr() + " IS NOT NULL");
        }
        for (var ff : cal.filters()) {
            DatasetField df = ds.field(ff.field()).orElseThrow();
            aliases.addAll(df.uses());
            where.add(" AND ")
                    .add(
                            Predicates.predicate(
                                    df.expr(),
                                    ff.op(),
                                    Predicates.typed(ff.values(), df),
                                    dialect));
        }
        for (RowFilter rf : permissions.rowFilters(model, ds, scope)) {
            where.add(" AND ").add(RowFilterSql.of(rf, aliases, dialect));
        }
        String select =
                "SELECT "
                        + joinField.expr()
                        + " AS bi_conv_key, "
                        + timeField.expr()
                        + " AS bi_conv_ts";
        Period switched = CaliberTimeline.switchesOn(ds, timeField) ? period : null;
        if (switched != null) {
            CaliberTimeline.requireCovered(ds, switched, ds.name());
        }
        Sql from = BaseTables.from(ds, aliases, switched, select + where.text(), dialect);
        return new Sql().add(select).add(" FROM ").add(from).add(where);
    }

    private static LocalDate shiftEnd(LocalDate end, int value, String unit) {
        return switch (unit) {
            case "hour" -> end.plusDays(Math.max(1, (value + 23) / 24));
            case "week" -> end.plusWeeks(value);
            case "month" -> end.plusMonths(value);
            default -> end.plusDays(value);
        };
    }

    private static String dateAdd(String col, int value, String unit, Dialect dialect) {
        String normalized = unit == null ? "day" : unit.toLowerCase(java.util.Locale.ROOT);
        return switch (dialect) {
            case POSTGRES -> {
                String pgUnit =
                        switch (normalized) {
                            case "hour" -> "hour";
                            case "week" -> "week";
                            case "month" -> "month";
                            default -> "day";
                        };
                yield "(" + col + " + INTERVAL '" + value + " " + pgUnit + "')";
            }
            case MYSQL, STARROCKS -> {
                String myUnit =
                        switch (normalized) {
                            case "hour" -> "HOUR";
                            case "week" -> "WEEK";
                            case "month" -> "MONTH";
                            default -> "DAY";
                        };
                yield "DATE_ADD(" + col + ", INTERVAL " + value + " " + myUnit + ")";
            }
            case CLICKHOUSE ->
                    switch (normalized) {
                        case "hour" -> "addHours(" + col + ", " + value + ")";
                        case "week" -> "addWeeks(" + col + ", " + value + ")";
                        case "month" -> "addMonths(" + col + ", " + value + ")";
                        default -> "addDays(" + col + ", " + value + ")";
                    };
            case ORACLE ->
                    switch (normalized) {
                        case "hour" -> "(" + col + " + NUMTODSINTERVAL(" + value + ", 'HOUR'))";
                        case "week" ->
                                "(" + col + " + NUMTODSINTERVAL(" + (value * 7) + ", 'DAY'))";
                        case "month" -> "ADD_MONTHS(" + col + ", " + value + ")";
                        default -> "(" + col + " + NUMTODSINTERVAL(" + value + ", 'DAY'))";
                    };
            case H2, SQLSERVER ->
                    switch (normalized) {
                        case "hour" -> "DATEADD(HOUR, " + value + ", " + col + ")";
                        case "week" -> "DATEADD(DAY, " + (value * 7) + ", " + col + ")";
                        case "month" -> "DATEADD(MONTH, " + value + ", " + col + ")";
                        default -> "DATEADD(DAY, " + value + ", " + col + ")";
                    };
        };
    }

    private static Metric requireMetric(SemanticModel model, Scope scope, String key) {
        return model.metric(key)
                .filter(m -> SemanticSearch.queryable(model, m, scope))
                .orElseThrow(() ->
                        new BiException(
                                ErrorCode.PERMISSION_DENIED, "转化依赖指标 " + key + " 不存在或无权访问"));
    }

    private static MetricCaliber requireCaliber(SemanticModel model, Metric m) {
        if (m.defaultCaliber() == null) {
            throw new BiException(ErrorCode.INVALID_QUERY, "指标 " + m.key() + " 没有生效口径");
        }
        MetricCaliber c = model.caliber(m.defaultCaliber()).orElseThrow();
        if (c.isComposite() || c.isConversion() || c.isRatio() || c.aggregation() == null) {
            throw new BiException(ErrorCode.INVALID_QUERY, "转化指标只能引用单一原子指标：" + m.key());
        }
        return c;
    }

    private static void verifyRelationEndpoints(
            SemanticModel model,
            OntologyAsset.OntologyRelation relationSpec,
            Dataset baseDs,
            Dataset convDs) {
        OntologyAsset fromAsset =
                model.ontologyAsset(relationSpec.source().id())
                        .filter(a -> a.revision() == relationSpec.source().revision())
                        .orElseThrow(() ->
                                new BiException(ErrorCode.INVALID_QUERY, "本体关系的源对象不存在或版本已过期"));
        OntologyAsset toAsset =
                model.ontologyAsset(relationSpec.target().id())
                        .filter(a -> a.revision() == relationSpec.target().revision())
                        .orElseThrow(() ->
                                new BiException(ErrorCode.INVALID_QUERY, "本体关系的目标对象不存在或版本已过期"));
        if (!baseDs.key().equals(fromAsset.dataset()) || !convDs.key().equals(toAsset.dataset())) {
            throw new BiException(ErrorCode.INVALID_QUERY, "本体关系绑定的数据集与转化基准/目标指标数据集不一致");
        }
    }

    private static DatasetField requireField(Dataset ds, String key) {
        return ds.field(key)
                .orElseThrow(() ->
                        new BiException(
                                ErrorCode.INCOMPATIBLE_GRAIN,
                                "数据集 " + ds.key() + " 缺少关联字段 " + key));
    }
}
