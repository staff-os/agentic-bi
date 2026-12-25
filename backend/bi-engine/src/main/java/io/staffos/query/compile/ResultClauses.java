package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.compile.SemanticCompiler.BoundDim;
import io.staffos.query.compile.SemanticCompiler.BoundMetric;
import io.staffos.query.compile.SemanticCompiler.Ctx;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery.OrderBy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The conditions on result columns and the order of the rows. */
final class ResultClauses {
    private ResultClauses() {}

    static Sql having(Ctx ctx, FilterNode n, Map<String, String> exprs, List<BoundMetric> metrics) {
        if (!n.isLeaf()) {
            boolean and = n.and() != null;
            List<FilterNode> children = java.util.Objects.requireNonNull(and ? n.and() : n.or());
            Sql sql = new Sql().add("(");
            for (int i = 0; i < children.size(); i++) {
                sql.add(i == 0 ? "" : and ? " AND " : " OR ")
                        .add(having(ctx, children.get(i), exprs, metrics));
            }
            return sql.add(")");
        }
        String field = java.util.Objects.requireNonNull(n.field());
        String column = OutputExpressions.metricNames(metrics).getOrDefault(field, field);
        String expr = exprs.get(column);
        if (expr == null
                || ctx.query().dimensions().stream().anyMatch(d -> d.dimension().equals(field))) {
            throw new BiException(
                    ErrorCode.INVALID_QUERY,
                    "having can only use metric, derived or compare columns; got " + field,
                    Map.of("field", field));
        }
        List<Object> values = new ArrayList<>();
        if (n.value() instanceof List<?> l) {
            values.addAll(l);
        } else if (n.value() != null) {
            values.add(n.value());
        }
        return Predicates.predicate(
                expr, java.util.Objects.requireNonNull(n.op()), values, ctx.dialect());
    }

    /**
     * @param exprs what to sort by for a column, when its name alone would not do
     */
    static String orderBy(
            Ctx ctx,
            List<OutputColumn> out,
            List<BoundDim> dims,
            Map<String, String> exprs,
            Map<String, String> computed) {
        // 指标来自几个数据集时，某个分组可能没有其中一项。各数据库对空值的排序不同，统一放在最后。
        boolean gaps =
                ctx.query().metrics().stream()
                                .flatMap(x -> ctx.model().datasetsOf(x.metric()).stream())
                                .distinct()
                                .count()
                        > 1;
        Map<String, String> byName = new LinkedHashMap<>();
        for (OutputColumn c : out) {
            byName.put(c.name(), c.name());
            byName.putIfAbsent(c.label(), c.name());
        }
        List<String> parts = new ArrayList<>();
        for (OrderBy o : ctx.query().orderBy()) {
            String col = byName.get(o.field());
            if (col == null) {
                throw new BiException(
                        ErrorCode.INVALID_QUERY,
                        "order_by field " + o.field() + " is not a result column",
                        Map.of("field", o.field(), "columns", List.copyOf(byName.values())));
            }
            if (ctx.masked().contains(col)) {
                throw new BiException(
                        ErrorCode.PERMISSION_DENIED, "该字段已脱敏，不能用于排序。", Map.of("masked", true));
            }
            // 分母为 0 的分组没有比例，对比期没有数据的分组没有变化，也不能排在最前。
            boolean empty =
                    out.stream().anyMatch(c -> c.name().equals(col) && OutputColumns.mayBeEmpty(c));
            if ((gaps || empty)
                    && dims.stream().noneMatch(d -> d.column().equals(col))
                    && !"period".equals(col)) {
                parts.add(
                        "CASE WHEN "
                                + computed.getOrDefault(col, col)
                                + " IS NULL THEN 1 ELSE 0 END ASC");
            }
            parts.add(exprs.getOrDefault(col, col) + (o.desc() ? " DESC" : " ASC"));
        }
        if (parts.isEmpty()) {
            if (ctx.grain() != null) {
                parts.add(exprs.getOrDefault("period", "period") + " ASC");
            }
            dims.stream()
                    .filter(d -> !ctx.masked().contains(d.column()))
                    .forEach(d -> parts.add(exprs.getOrDefault(d.column(), d.column()) + " ASC"));
        }
        return String.join(", ", parts);
    }
}
