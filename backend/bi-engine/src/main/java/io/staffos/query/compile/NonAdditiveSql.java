package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.NonAdditiveSpec;
import io.staffos.semantic.model.NonAdditiveSpec.WindowChoice;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * 精细化半累加窗口编译：当指标口径声明 {@link NonAdditiveSpec} 时，先应用时间区间、查询筛选与行级权限，再按配置分组维度（若为空则按查询维度）及时间粒度桶分区，
 * 沿非可加维度取最大（最新快照）或最小（最早快照）行后再聚合，覆盖「按仓库+商品分别取最新库存汇总」「按月走势保留各月期末快照」与「期初余额」场景。
 */
public final class NonAdditiveSql {
    private NonAdditiveSql() {}

    static @Nullable NonAdditiveSpec find(SemanticCompiler.Branch br) {
        return br.nonAdditive();
    }

    static void requireAccess(
            Dataset ds, @Nullable NonAdditiveSpec spec, PermissionEngine permissions, Scope scope) {
        if (spec == null) {
            return;
        }
        ds.field(spec.dimension()).ifPresent(f -> permissions.requireField(ds, f, scope));
        for (String groupKey : spec.windowGroupings()) {
            ds.field(groupKey).ifPresent(f -> permissions.requireField(ds, f, scope));
        }
    }

    static String branchKey(@Nullable NonAdditiveSpec spec) {
        if (spec == null) {
            return "";
        }
        return spec.dimension()
                + ":"
                + spec.choice().name()
                + ":"
                + String.join(",", spec.windowGroupings());
    }

    static String groupKey(SemanticCompiler.BoundMetric m, String timeField, boolean last) {
        var na = m.caliber().nonAdditive();
        String base = m.dataset().key() + "|" + timeField + "|" + last + "|" + branchKey(na);
        return na == null ? base : base + "|" + m.caliber().filters();
    }

    record AttachArgs(
            SemanticCompiler.Ctx ctx,
            SemanticCompiler.Branch br,
            Sql select,
            Set<String> aliases,
            @Nullable DatasetField timeField,
            @Nullable Period switched,
            List<SemanticCompiler.BoundDim> dims,
            @Nullable String grain,
            Sql where,
            String usedIn) {}

    static Sql attach(AttachArgs args) {
        NonAdditiveSpec spec = args.br().nonAdditive();
        if (spec == null) {
            Sql from =
                    BaseTables.from(
                            args.br().dataset(),
                            args.aliases(),
                            args.switched(),
                            args.usedIn(),
                            args.ctx().dialect());
            return args.select().add(" FROM ").add(from).add(args.where());
        }
        Sql from = windowedFrom(args, spec);
        return args.select().add(" FROM ").add(from);
    }

    private static Sql windowedFrom(AttachArgs args, NonAdditiveSpec spec) {
        Dataset ds = args.br().dataset();
        Set<String> aliases = args.aliases();
        DatasetField timeField = args.timeField();
        Period switched = args.switched();
        List<SemanticCompiler.BoundDim> dims = args.dims();
        String grain = args.grain();
        Sql where = args.where();
        String usedIn = args.usedIn();
        Dialect dialect = args.ctx().dialect();
        DatasetField orderField =
                ds.field(spec.dimension())
                        .orElseThrow(() ->
                                new BiException(
                                        ErrorCode.INVALID_QUERY,
                                        "半累加窗口维度 " + spec.dimension() + " 不存在于数据集 " + ds.key()));
        if (orderField.calculated() || !ds.baseAlias().equals(orderField.alias())) {
            throw new BiException(
                    ErrorCode.INVALID_QUERY, "半累加窗口维度 " + spec.dimension() + " 必须来自主表物理列");
        }

        Set<String> innerAliases = new LinkedHashSet<>(aliases);
        innerAliases.addAll(orderField.uses());
        List<String> partitionExprs = new ArrayList<>();
        if (!spec.windowGroupings().isEmpty()) {
            for (String groupKey : spec.windowGroupings()) {
                DatasetField gf =
                        ds.field(groupKey)
                                .orElseThrow(() ->
                                        new BiException(
                                                ErrorCode.INVALID_QUERY,
                                                "半累加分组字段 " + groupKey + " 不存在于数据集 " + ds.key()));
                innerAliases.addAll(gf.uses());
                partitionExprs.add(gf.expr());
            }
        } else {
            for (SemanticCompiler.BoundDim d : dims) {
                DatasetField df = ds.fieldForDimension(d.dim().key()).orElseThrow();
                innerAliases.addAll(df.uses());
                partitionExprs.add(df.expr());
            }
        }
        if (grain != null && timeField != null) {
            innerAliases.addAll(timeField.uses());
            String day = TimeColumn.day(timeField, timeField.expr(), dialect);
            String bucket = dialect.bucket(day, grain);
            if (!partitionExprs.contains(bucket)) {
                partitionExprs.add(bucket);
            }
        }

        Sql innerWhere = new Sql().add(where);
        for (var ff : args.br().metrics().getFirst().caliber().filters()) {
            DatasetField df = ds.field(ff.field()).orElseThrow();
            innerAliases.addAll(df.uses());
            innerWhere
                    .add(" AND ")
                    .add(
                            Predicates.predicate(
                                    df.expr(),
                                    ff.op(),
                                    Predicates.typed(ff.values(), df),
                                    dialect));
        }

        String dir = spec.choice() == WindowChoice.MIN ? "ASC" : "DESC";
        String innerUsed =
                usedIn
                        + " "
                        + orderField.expr()
                        + " "
                        + String.join(", ", partitionExprs)
                        + " "
                        + innerWhere.text();
        Sql innerFrom = BaseTables.from(ds, innerAliases, switched, innerUsed, dialect);

        Sql inner =
                new Sql()
                        .add("(SELECT ")
                        .add(ds.baseAlias())
                        .add(".*, DENSE_RANK() OVER (")
                        .add(
                                partitionExprs.isEmpty()
                                        ? ""
                                        : "PARTITION BY " + String.join(", ", partitionExprs) + " ")
                        .add("ORDER BY ")
                        .add(orderField.expr())
                        .add(" ")
                        .add(dir)
                        .add(") AS bi_na_rn FROM ")
                        .add(innerFrom)
                        .add(innerWhere)
                        .add(") bi_na_win WHERE bi_na_win.bi_na_rn = 1");

        Sql outerJoins = new Sql().add(" " + ds.baseAlias());
        for (Dataset.Join j : BaseTables.orderedJoins(ds, aliases)) {
            outerJoins
                    .add(j.type() == JoinType.LEFT ? " LEFT JOIN " : " JOIN ")
                    .add(BaseTables.joinSource(ds, j, dialect))
                    .add(" ")
                    .add(j.alias())
                    .add(" ON ")
                    .add(BaseTables.condition(ds, j, dialect));
        }
        return new Sql().add("(SELECT * FROM ").add(inner).add(")").add(outerJoins);
    }
}
