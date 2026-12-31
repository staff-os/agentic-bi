package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler.BoundMetric;
import io.staffos.query.protocol.QuantityUnit;
import io.staffos.query.protocol.SemanticQuery.Projection;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.CaliberResolver;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 只对同一主表、同一业务日期的原始单价和数量逐行计价。列来自授权绑定，倍率来自单位枚举。 */
final class RowCost {
    private RowCost() {}

    static BoundMetric bind(
            SemanticModel model,
            Scope scope,
            PermissionEngine permissions,
            Metric amount,
            MetricCaliber c,
            CaliberResolver.Source source,
            Metric price,
            MetricCaliber p,
            Projection projection) {
        checkCalibers(model, c, p, projection);
        var ds = model.dataset(c.dataset()).orElseThrow(RowCost::invalid);
        permissions.requireDomain(model, ds.domain(), scope, "dataset");
        var quantity = ds.field(aggregation(c).field()).orElseThrow(RowCost::invalid);
        var rate = ds.field(aggregation(p).field()).orElseThrow(RowCost::invalid);
        checkFields(ds, quantity, rate, permissions, scope, c, amount.unit());
        var unit = price.unit().split("/", -1);
        if (unit.length != 2 || !unit[0].matches("元|CNY|美元|USD|欧元|EUR|港币")) {
            throw invalid();
        }
        var scale = QuantityUnit.pricing(amount.unit(), unit[1]);
        if (scale == null) {
            throw invalid();
        }
        boolean weighted = "weighted_price".equals(projection.operation());
        String label =
                weighted
                        ? price.name() + "（按" + amount.name() + "加权）"
                        : amount.name() + " × " + price.name() + "（逐行合计）";
        String key = Projection.COLUMN;
        String scaled =
                "(1.0 * "
                        + quantity.expr()
                        + " * "
                        + scale.numerator()
                        + " / "
                        + scale.denominator()
                        + ")";
        String expr = "(" + scaled + " * " + rate.expr() + ")";
        var fields = new ArrayList<>(ds.fields());
        fields.add(
                new Dataset.DatasetField(
                        key,
                        expr,
                        "DECIMAL",
                        SemanticType.MEASURE,
                        0,
                        null,
                        label,
                        List.of(ds.baseAlias()),
                        List.of(quantity.key(), rate.key())));
        String weightKey = key + "_weight";
        if (weighted) {
            if (ds.field(weightKey).isPresent()) {
                throw invalid();
            }
            // 分母必须排除缺价行，同时保留真正为零的观测。分子按 SQL 乘法自然排除缺值。
            fields.add(
                    new Dataset.DatasetField(
                            weightKey,
                            "(CASE WHEN " + rate.expr() + " IS NOT NULL THEN " + scaled + " END)",
                            "DECIMAL",
                            SemanticType.MEASURE,
                            0,
                            null,
                            amount.name(),
                            List.of(ds.baseAlias()),
                            List.of(quantity.key(), rate.key())));
        }
        var projected =
                new Dataset(
                        ds.key(),
                        ds.name(),
                        ds.domain(),
                        ds.type(),
                        ds.grain(),
                        ds.dataSource(),
                        ds.baseTable(),
                        ds.baseAlias(),
                        ds.joins(),
                        ds.timeField(),
                        ds.freshnessSla(),
                        fields,
                        ds.baseSql(),
                        ds.family(),
                        ds.baseFilters());
        var id =
                c.id()
                        + "~"
                        + Hashing.shortSha256(
                                projection.operation()
                                        + ":"
                                        + p.id()
                                        + ":"
                                        + quantity.key()
                                        + ":"
                                        + rate.key()
                                        + ":"
                                        + price.unit()
                                        + ":"
                                        + amount.unit());
        var metric =
                new Metric(
                        amount.key(),
                        label,
                        List.of(),
                        "",
                        amount.domain(),
                        amount.type(),
                        weighted ? price.unit() : unit[0],
                        "number",
                        amount.polarity(),
                        id,
                        amount.owner(),
                        List.of(),
                        null);
        var caliber =
                new MetricCaliber(
                        id,
                        amount.key(),
                        c.version(),
                        ds.key(),
                        weighted ? null : new Aggregation(AggFunction.SUM, key),
                        weighted ? new Aggregation(AggFunction.SUM, key) : null,
                        weighted ? new Aggregation(AggFunction.SUM, weightKey) : null,
                        List.of(),
                        c.timeField(),
                        weighted ? Additivity.NON_ADDITIVE : Additivity.ADDITIVE,
                        c.scenario(),
                        c.effectiveFrom(),
                        c.effectiveTo(),
                        c.status(),
                        null,
                        null,
                        null,
                        null,
                        null);
        return new BoundMetric(key, label, metric, caliber, source, projected);
    }

    private static void checkFields(
            Dataset ds,
            Dataset.DatasetField quantity,
            Dataset.DatasetField rate,
            PermissionEngine permissions,
            Scope scope,
            MetricCaliber c,
            String quantityUnit) {
        // 一份数据中的多个数量列可以同单位。只认当前实际绑定的数量列自己的证据。
        var verified = quantity.pricingUnits();
        if (verified != null && !verified.contains(quantityUnit)) {
            throw invalid();
        }
        if (ds.family() != null
                || ds.baseSql() != null
                || quantity.equals(rate)
                || ds.field(Projection.COLUMN).isPresent()
                || !Objects.equals(ds.timeField(), c.timeField())) {
            throw invalid();
        }
        for (var f : List.of(quantity, rate)) {
            permissions.requireField(ds, f, scope);
            if (f.calculated()
                    || f.sensitivity() != 0
                    || f.semanticType() != SemanticType.MEASURE
                    || !f.expr().startsWith(ds.baseAlias() + ".")) {
                throw invalid();
            }
        }
    }

    private static Aggregation aggregation(MetricCaliber caliber) {
        var agg = caliber.aggregation();
        if (agg == null) {
            throw invalid();
        }
        return agg;
    }

    private static void checkCalibers(
            SemanticModel model, MetricCaliber c, MetricCaliber p, Projection projection) {
        if (!Objects.equals(c.dataset(), p.dataset())
                || c.isComposite()
                || p.isComposite()
                || !c.filters().isEmpty()
                || !p.filters().isEmpty()
                || c.additivity() != Additivity.ADDITIVE
                || c.nonAdditive() != null
                || p.nonAdditive() != null
                || aggregation(c).fn() != AggFunction.SUM
                || aggregation(p).fn() != AggFunction.AVG
                || !aggregation(p).field().equals(projection.field())
                || !Objects.equals(c.timeField(), p.timeField())
                || model.metric(Projection.COLUMN).isPresent()) {
            throw invalid();
        }
    }

    private static BiException invalid() {
        return new BiException(ErrorCode.INVALID_QUERY, "请确认同一行上的数量、单价和计价单位");
    }
}
