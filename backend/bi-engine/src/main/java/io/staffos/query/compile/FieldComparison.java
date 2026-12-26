package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler.Ctx;
import io.staffos.query.protocol.FilterNode;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.service.SemanticSearch;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/** 单条记录的两个度量在聚合前比较。两端只接受当前目录核验过的主表列。 */
final class FieldComparison {
    private FieldComparison() {}

    static Sql compile(
            Ctx ctx,
            FilterNode node,
            Dataset ds,
            PermissionEngine permissions,
            Set<String> aliases) {
        if (!(node.value() instanceof String key)
                || !ds.key().equals(ctx.query().dataset())
                || ds.family() != null
                || ctx.spec().allRecords()) {
            throw invalid();
        }
        var left = field(ds, Objects.requireNonNull(node.field()), ctx, permissions);
        var right = field(ds, key, ctx, permissions);
        if (left.expr().equalsIgnoreCase(right.expr())
                || !binding(left, ds, ctx).equals(binding(right, ds, ctx))) {
            throw invalid();
        }
        String operator =
                switch (Objects.requireNonNull(node.op())) {
                    case "lt_field" -> " < ";
                    case "eq_field" -> " = ";
                    case "ne_field" -> " <> ";
                    case "gt_field" -> " > ";
                    case "lte_field" -> " <= ";
                    case "gte_field" -> " >= ";
                    default -> throw invalid();
                };
        aliases.addAll(left.uses());
        aliases.addAll(right.uses());
        return new Sql().add("(").add(left.expr()).add(operator).add(right.expr()).add(")");
    }

    private static DatasetField field(
            Dataset ds, String key, Ctx ctx, PermissionEngine permissions) {
        var f = ds.field(key).orElseThrow(FieldComparison::invalid);
        if (f.calculated()
                || !f.alias().equals(ds.baseAlias())
                || f.sensitivity() != 0
                || f.dimension() != null
                || f.semanticType() != SemanticType.MEASURE) {
            throw invalid();
        }
        permissions.requireField(ds, f, ctx.scope());
        return f;
    }

    private record Binding(String unit, String time) {}

    /** 同一物理列存在冲突口径时，不因调用方只提交字段键就省略口径确认。 */
    private static Binding binding(DatasetField field, Dataset ds, Ctx ctx) {
        var bindings = new HashSet<Binding>();
        for (var m : ctx.model().metrics()) {
            if (m.defaultCaliber() == null
                    || !SemanticSearch.queryable(ctx.model(), m, ctx.scope())) {
                continue;
            }
            var c = ctx.model().caliber(m.defaultCaliber()).orElse(null);
            if (c == null
                    || !ds.key().equals(c.dataset())
                    || !c.filters().isEmpty()
                    || c.additivity() != Additivity.ADDITIVE) {
                continue;
            }
            var agg = c.aggregation();
            if (agg != null && agg.fn() == AggFunction.SUM && agg.field().equals(field.key())) {
                if (m.unit().isBlank() || !Objects.equals(c.timeField(), ds.timeField())) {
                    throw invalid();
                }
                bindings.add(new Binding(m.unit(), c.timeField()));
            }
        }
        if (bindings.size() != 1) {
            throw invalid();
        }
        return bindings.iterator().next();
    }

    private static BiException invalid() {
        return new BiException(ErrorCode.INVALID_QUERY, "单条记录比较需要同一主表中有权限、单位和时间口径一致的两个数值字段");
    }
}
