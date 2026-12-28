package io.staffos.query.compile;

import io.staffos.query.compile.SemanticCompiler.Ctx;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.MetricCaliber;
import java.util.Set;

/** 共享聚合生成器，条件仅作用于当前度量，不移动到全局筛选。 */
final class MeasureSql {
    private MeasureSql() {}

    static Sql measure(Ctx ctx, Dataset ds, MetricCaliber c, Set<String> aliases) {
        if (c.isRatio()) {
            var result =
                    new Sql()
                            .add("CAST(")
                            .add(
                                    agg(
                                            ctx,
                                            ds,
                                            java.util.Objects.requireNonNull(c.numerator()),
                                            c,
                                            aliases))
                            .add(" AS " + ctx.dialect().doubleType() + ") / NULLIF(CAST(")
                            .add(
                                    agg(
                                            ctx,
                                            ds,
                                            java.util.Objects.requireNonNull(c.denominator()),
                                            c,
                                            aliases))
                            .add(" AS " + ctx.dialect().doubleType() + "), 0)");
            var metric = ctx.query().metrics().getFirst();
            var projection = metric.projection();
            if (projection != null && "weighted_price".equals(projection.operation())) {
                var denominator = java.util.Objects.requireNonNull(c.denominator());
                var weight = ds.field(denominator.field()).orElseThrow();
                return new Sql()
                        .add("CASE WHEN MIN(")
                        .add(weight.expr())
                        .add(") < 0 THEN NULL ELSE ")
                        .add(result)
                        .add(" END");
            }
            return result;
        }
        return agg(ctx, ds, java.util.Objects.requireNonNull(c.aggregation()), c, aliases);
    }

    private static Sql agg(
            Ctx ctx, Dataset ds, Aggregation a, MetricCaliber c, Set<String> aliases) {
        DatasetField f = ds.field(a.field()).orElseThrow();
        aliases.addAll(f.uses());
        Sql value = new Sql();
        if (c.filters().isEmpty()) {
            value.add(f.expr());
        } else {
            value.add("CASE WHEN ");
            for (int i = 0; i < c.filters().size(); i++) {
                FieldFilter ff = c.filters().get(i);
                DatasetField cf = ds.field(ff.field()).orElseThrow();
                aliases.addAll(cf.uses());
                value.add(i == 0 ? "" : " AND ")
                        .add(
                                Predicates.predicate(
                                        cf.expr(),
                                        ff.op(),
                                        Predicates.typed(ff.values(), cf),
                                        ctx.dialect()));
            }
            value.add(" THEN " + f.expr() + " END");
        }
        String type = ctx.dialect().widen(a.fn(), f);
        return new Sql()
                .add(ctx.dialect().aggregate(a.fn()) + (type.isEmpty() ? "" : "CAST("))
                .add(value)
                .add(type.isEmpty() ? ")" : " AS " + type + "))");
    }
}
