package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.compile.SemanticCompiler.BoundMetric;
import io.staffos.query.compile.SemanticCompiler.Branch;
import io.staffos.query.compile.SemanticCompiler.Ctx;
import io.staffos.semantic.model.Dataset.DatasetField;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 最新快照在本次聚合 SQL 内确定，编译、预检和解释不探测业务库。 */
final class SnapshotDay {
    private SnapshotDay() {}

    static void validate(
            List<OutputColumn> out,
            List<BoundMetric> metrics,
            io.staffos.query.acl.PermissionEngine permissions,
            io.staffos.common.Scope scope) {
        var first = metrics.getFirst();
        var ds = first.dataset();
        permissions.requireField(
                ds, SemanticCompiler.timeField(ds, first.caliber().timeField()), scope);
        for (var filter : first.caliber().filters()) {
            permissions.requireField(ds, ds.field(filter.field()).orElseThrow(), scope);
        }
        if (out.stream().anyMatch(c -> CompiledQuery.SNAPSHOT_DAY.equalsIgnoreCase(c.name()))
                || metrics.stream()
                        .anyMatch(m -> CompiledQuery.SNAPSHOT_DAY.equalsIgnoreCase(m.column()))) {
            throw new BiException(ErrorCode.INVALID_QUERY, "快照日期与输出列重名，请明确指定日期");
        }
    }

    static Sql output(DatasetField time, Dialect dialect) {
        return new Sql()
                .add(
                        "MAX("
                                + TimeColumn.day(time, time.expr(), dialect)
                                + ") AS "
                                + CompiledQuery.SNAPSHOT_DAY);
    }

    /** 所有分组共享同一业务日。锁定日期前先用相同的用户筛选、行权限、口径条件排除无效记录。 */
    static void restrict(
            Ctx ctx,
            Branch branch,
            DatasetField time,
            Sql where,
            Set<String> aliases,
            String selected) {
        if (NonAdditiveSql.find(branch) != null) {
            return;
        }
        var ds = branch.dataset();
        var dialect = ctx.dialect();
        var day = TimeColumn.day(time, time.expr(), dialect);
        var scope = new Sql().add(where);
        var caliber = branch.metrics().getFirst().caliber();
        for (var condition : caliber.filters()) {
            var field = ds.field(condition.field()).orElseThrow();
            aliases.addAll(field.uses());
            scope.add(" AND ")
                    .add(
                            Predicates.predicate(
                                    field.expr(),
                                    condition.op(),
                                    Predicates.typed(condition.values(), field),
                                    dialect));
        }
        // 同一天的个别指标无值时保留空值，不拼接另一天的数。
        scope.add(" AND (");
        for (int i = 0; i < branch.metrics().size(); i++) {
            var agg = Objects.requireNonNull(branch.metrics().get(i).caliber().aggregation());
            var field = ds.field(agg.field()).orElseThrow();
            scope.add(i == 0 ? "" : " OR ").add(field.expr() + " IS NOT NULL");
        }
        scope.add(")");
        var from = BaseTables.from(ds, aliases, null, selected + " " + scope.text(), dialect);
        where.add(" AND " + day + " = (SELECT MAX(" + day + ") FROM ")
                .add(from)
                .add(scope)
                .add(")");
    }
}
