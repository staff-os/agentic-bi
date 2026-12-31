package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler.BoundMetric;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.Projection;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.CaliberResolver;
import java.util.List;

/** 单次查询的临时口径。只构造聚合与条件，表绑定、租户行权限和参数化仍走普通编译器。 */
final class ProjectedMeasure {
    private ProjectedMeasure() {}

    /** 全历史只用于非分段明细表的当前状态计数，禁止跨期快照相加。 */
    static void checkHistory(SemanticQuery q, List<BoundMetric> computed) {
        if (computed.size() != 1
                || q.detailRows()
                || !q.derived().isEmpty()
                || q.filters() == null) {
            throw invalid();
        }
        var metric = computed.getFirst();
        var c = metric.caliber();
        var a = c.aggregation();
        if (a == null
                || a.fn() != AggFunction.COUNT
                || c.additivity() != Additivity.ADDITIVE
                || metric.dataset().family() != null) {
            throw invalid();
        }
    }

    static BoundMetric bind(
            SemanticQuery q,
            SemanticModel model,
            Scope scope,
            PermissionEngine permissions,
            Metric base,
            MetricCaliber c,
            CaliberResolver.Source source,
            Projection p) {
        var agg = c.aggregation();
        if (q.detailRows()
                || agg == null
                || c.isComposite()
                || c.additivity() != Additivity.ADDITIVE
                // 临时口径不带窗口，派生后会把每天的快照相加
                || c.nonAdditive() != null
                || model.metric(Projection.COLUMN).isPresent()
                || p.field() == null
                || p.field().isBlank()) {
            throw invalid();
        }
        var ds = model.dataset(c.dataset()).orElseThrow(ProjectedMeasure::invalid);
        permissions.requireDomain(model, ds.domain(), scope, "dataset");
        permissions.requireField(
                ds, ds.field(agg.field()).orElseThrow(ProjectedMeasure::invalid), scope);
        Shape shape =
                switch (p.operation()) {
                    case "average" -> average(ds, c, agg, p, permissions, scope);
                    case "subset" -> subset(model, ds, c, agg, base, p, permissions, scope);
                    default -> throw invalid();
                };
        var id =
                c.id()
                        + "~"
                        + Hashing.shortSha256(p.operation() + ":" + p.field() + ":" + p.value());
        var metric =
                new Metric(
                        base.key(),
                        shape.label(),
                        List.of(),
                        "",
                        base.domain(),
                        base.type(),
                        shape.unit(),
                        "number",
                        base.polarity(),
                        id,
                        base.owner(),
                        List.of(),
                        null);
        var caliber =
                new MetricCaliber(
                        id,
                        base.key(),
                        c.version(),
                        ds.key(),
                        shape.aggregation(),
                        null,
                        null,
                        shape.filters(),
                        c.timeField(),
                        shape.additivity(),
                        c.scenario(),
                        c.effectiveFrom(),
                        c.effectiveTo(),
                        c.status(),
                        null,
                        null,
                        null,
                        null,
                        null);
        return new BoundMetric(Projection.COLUMN, shape.label(), metric, caliber, source, ds);
    }

    private static Shape average(
            Dataset ds,
            MetricCaliber c,
            Aggregation agg,
            Projection p,
            PermissionEngine permissions,
            Scope scope) {
        if (agg.fn() != AggFunction.COUNT || !c.filters().isEmpty() || p.value() != null) {
            throw invalid();
        }
        var f = ds.field(p.field()).orElseThrow(ProjectedMeasure::invalid);
        permissions.requireField(ds, f, scope);
        if (f.semanticType() != SemanticType.MEASURE
                || f.sensitivity() != 0
                || f.calculated()
                || f.description() == null
                || f.description().isBlank()) {
            throw invalid();
        }
        String name = f.description().split("[：:]", 2)[0].strip();
        String unit =
                name.endsWith("天数")
                        ? "天"
                        : name.endsWith("秒数")
                                ? "秒"
                                : name.endsWith("评分") ? "分" : name.endsWith("分钟") ? "分钟" : "";
        return new Shape(
                new Aggregation(AggFunction.AVG, f.key()),
                List.of(),
                "平均" + name,
                unit,
                Additivity.NON_ADDITIVE);
    }

    private static Shape subset(
            SemanticModel model,
            Dataset ds,
            MetricCaliber c,
            Aggregation agg,
            Metric base,
            Projection p,
            PermissionEngine permissions,
            Scope scope) {
        String value = p.value();
        if ((agg.fn() != AggFunction.COUNT && agg.fn() != AggFunction.SUM)
                || value == null
                || value.isBlank()
                || value.length() > 128) {
            throw invalid();
        }
        var dim = model.dimension(p.field()).orElseThrow(ProjectedMeasure::invalid);
        permissions.requireDomain(model, dim.domain(), scope, "dimension");
        var f = ds.fieldForDimension(dim.key()).orElseThrow(ProjectedMeasure::invalid);
        permissions.requireField(ds, f, scope);
        var filters = new java.util.ArrayList<>(c.filters());
        filters.add(new FieldFilter(f.key(), "eq", List.of(value)));
        return new Shape(
                agg,
                filters,
                dim.name() + "为" + value + "的" + base.name(),
                base.unit(),
                c.additivity());
    }

    private record Shape(
            Aggregation aggregation,
            List<FieldFilter> filters,
            String label,
            String unit,
            Additivity additivity) {}

    private static BiException invalid() {
        return new BiException(ErrorCode.INVALID_QUERY, "无法使用该临时口径");
    }
}
