package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.NonAdditiveSpec;
import io.staffos.semantic.model.NonAdditiveSpec.WindowChoice;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * 精细化半累加窗口编译：当指标口径声明 {@link NonAdditiveSpec} 时，按 {@code windowGroupings} 分区、按非可加维度取最大（最新快照）或最小（最早快照）行后再聚合，
 * 覆盖「按仓库+商品分别取最新库存汇总」与「期初余额」场景。
 */
public final class NonAdditiveSql {
    private NonAdditiveSql() {}

    static @Nullable NonAdditiveSpec find(SemanticCompiler.Branch br) {
        return br.metrics().stream()
                .map(m -> m.caliber().nonAdditive())
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    static Sql from(
            Dataset ds,
            Set<String> aliases,
            @Nullable NonAdditiveSpec spec,
            @Nullable DatasetField timeField,
            @Nullable Period period,
            @Nullable Period switched,
            String usedIn,
            Dialect dialect) {
        if (spec == null) {
            return BaseTables.from(ds, aliases, switched, usedIn, dialect);
        }
        Sql joins = new Sql().add(" " + ds.baseAlias());
        for (Dataset.Join j : ds.joins()) {
            if (aliases.contains(j.alias())) {
                joins.add(j.type() == JoinType.LEFT ? " LEFT JOIN " : " JOIN ")
                        .add(BaseTables.joinSource(ds, j, dialect))
                        .add(" ")
                        .add(j.alias())
                        .add(" ON ")
                        .add(BaseTables.condition(ds, j, dialect));
            }
        }
        Set<String> cols = CaliberTimeline.columnsRead(ds, usedIn + joins.text());
        return windowedBase(ds, spec, timeField, period, switched, cols, dialect).add(joins);
    }

    /**
     * 将主表来源包裹为窗口去重子查询，每组仅保留 {@code choice}（MAX/MIN）对应的一条快照记录。
     *
     * @param ds 数据集
     * @param spec 半累加窗口配置
     * @param timeField 主时间字段
     * @param period 查询区间（可空）
     * @param switched 分段底表区间（可空）
     * @param columns 读取的底表列
     * @param dialect 方言
     */
    public static Sql windowedBase(
            Dataset ds,
            NonAdditiveSpec spec,
            @Nullable DatasetField timeField,
            @Nullable Period period,
            @Nullable Period switched,
            Set<String> columns,
            Dialect dialect) {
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
        List<String> partitionCols = new ArrayList<>();
        for (String groupKey : spec.windowGroupings()) {
            DatasetField gf =
                    ds.field(groupKey)
                            .orElseThrow(() ->
                                    new BiException(
                                            ErrorCode.INVALID_QUERY,
                                            "半累加分组字段 " + groupKey + " 不存在于数据集 " + ds.key()));
            if (gf.calculated() || !ds.baseAlias().equals(gf.alias())) {
                throw new BiException(
                        ErrorCode.INVALID_QUERY, "半累加分组字段 " + groupKey + " 必须来自主表物理列");
            }
            partitionCols.add(dialect.identifier(bareColumn(gf)));
        }
        String orderCol = dialect.identifier(bareColumn(orderField));
        String dir = spec.choice() == WindowChoice.MIN ? "ASC" : "DESC";
        Sql base = CaliberTimeline.resolveTableFamilySource(ds, switched, columns, dialect);

        Sql inner =
                new Sql()
                        .add("(SELECT bi_na_src.*, ROW_NUMBER() OVER (")
                        .add(
                                partitionCols.isEmpty()
                                        ? ""
                                        : "PARTITION BY " + String.join(", ", partitionCols) + " ")
                        .add("ORDER BY ")
                        .add(orderCol)
                        .add(" ")
                        .add(dir)
                        .add(") AS bi_na_rn FROM ")
                        .add(base)
                        .add(" bi_na_src");
        if (timeField != null && period != null && ds.baseAlias().equals(timeField.alias())) {
            inner.add(" WHERE ")
                    .add(
                            TimeColumn.inPeriod(
                                    timeField,
                                    "bi_na_src." + dialect.identifier(bareColumn(timeField)),
                                    period,
                                    dialect));
        }
        inner.add(") bi_na_win WHERE bi_na_win.bi_na_rn = 1");
        return new Sql().add("(SELECT * FROM ").add(inner).add(")");
    }

    private static String bareColumn(DatasetField f) {
        int dot = f.expr().indexOf('.');
        return dot < 0 ? f.expr() : f.expr().substring(dot + 1);
    }
}
