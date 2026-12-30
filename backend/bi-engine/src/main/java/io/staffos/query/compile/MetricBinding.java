package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler.BoundMetric;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricExpression;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.CaliberResolver;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Binds a query's metrics to calibers, expanding composite metrics into their inputs. */
final class MetricBinding {
    private final Binder binder;
    private final CaliberResolver calibers;

    MetricBinding(Binder binder, CaliberResolver calibers) {
        this.binder = binder;
        this.calibers = calibers;
    }

    /**
     * The metrics a query shows, and the atomic metrics it aggregates: the shown atomic metrics plus
     * the hidden inputs of composite metrics.
     */
    record Bound(List<BoundMetric> visible, List<BoundMetric> computed) {}

    Bound bind(
            SemanticQuery q,
            SemanticModel model,
            Scope scope,
            List<String> warnings,
            PermissionEngine permissions) {
        Map<String, BoundMetric> visible = new LinkedHashMap<>();
        Map<String, BoundMetric> computed = new LinkedHashMap<>();
        for (MetricRef ref : q.metrics()) {
            Metric metric = binder.metric(model, ref.metric(), scope);
            var resolved = calibers.resolve(model, metric.key(), ref.caliber(), scope.userId());
            var projection = ref.projection();
            if (projection != null) {
                if (projection.pricing()) {
                    if (q.metrics().size() != 1
                            || projection.value() == null
                            || q.detailRows()
                            || !q.derived().isEmpty()
                            || ref.alias() != null
                            || ref.caliber() != null) {
                        throw new BiException(ErrorCode.INVALID_QUERY, "逐行金额需要单独绑定两个原始字段");
                    }
                    permissions.requireDomain(model, metric.domain(), scope, "metric");
                    var price = binder.metric(model, projection.value(), scope);
                    permissions.requireDomain(model, price.domain(), scope, "metric");
                    if (!price.key().equals(projection.value())
                            || !metric.key().equals(ref.metric())) {
                        throw new BiException(ErrorCode.INVALID_QUERY, "逐行计价必须使用已确认的指标标识");
                    }
                    var per = calibers.resolve(model, price.key(), null, scope.userId());
                    if (!resolved.caliber().id().equals(metric.defaultCaliber())
                            || !per.caliber().id().equals(price.defaultCaliber())) {
                        throw new BiException(ErrorCode.INVALID_QUERY, "逐行计价需要核对两个指标的当前发布口径");
                    }
                    var projected =
                            RowCost.bind(
                                    model,
                                    scope,
                                    permissions,
                                    metric,
                                    resolved.caliber(),
                                    resolved.source(),
                                    price,
                                    per.caliber(),
                                    projection);
                    warnings.add(
                            "临时计算："
                                    + projected.label()
                                    + "，只累计数量和单价均有值的行"
                                    + ("weighted_price".equals(projection.operation())
                                            ? "；存在负权重或权重和为零时不返回均价"
                                            : ""));
                    return new Bound(List.of(projected), List.of(projected));
                }
                BoundMetric projected =
                        ProjectedMeasure.bind(
                                q,
                                model,
                                scope,
                                permissions,
                                metric,
                                resolved.caliber(),
                                resolved.source(),
                                ref.projection());
                if (computed.putIfAbsent(projected.column(), projected) != null) {
                    throw new BiException(ErrorCode.INVALID_QUERY, "一次仅允许一个临时口径");
                }
                visible.put(projected.column(), projected);
                warnings.add("临时计算：" + projected.label());
                continue;
            }
            String label = ref.alias() == null ? metric.name() : ref.alias();
            String expression = resolved.caliber().expression();
            if (expression != null) {
                BoundMetric first = null;
                for (String dep : MetricExpression.metrics(expression)) {
                    Metric input = binder.metric(model, dep, scope);
                    var c = calibers.resolve(model, input.key(), null, scope.userId());
                    BoundMetric b = bindAtomic(model, computed, input, input.name(), c, warnings);
                    first = first == null ? b : first;
                }
                visible.putIfAbsent(
                        metric.key(),
                        new BoundMetric(
                                metric.key(),
                                label,
                                metric,
                                resolved.caliber(),
                                resolved.source(),
                                java.util.Objects.requireNonNull(first).dataset()));
                continue;
            }
            BoundMetric b = bindAtomic(model, computed, metric, label, resolved, warnings);
            visible.putIfAbsent(metric.key(), b);
        }
        return new Bound(List.copyOf(visible.values()), List.copyOf(computed.values()));
    }

    private static BoundMetric bindAtomic(
            SemanticModel model,
            Map<String, BoundMetric> computed,
            Metric metric,
            String label,
            CaliberResolver.Resolved resolved,
            List<String> warnings) {
        BoundMetric existing = computed.get(metric.key());
        if (existing != null) {
            if (!existing.caliber().id().equals(resolved.caliber().id())) {
                throw new BiException(
                        ErrorCode.CALIBER_CONFLICT,
                        metric.key() + " is used with two calibers in one query",
                        Map.of(
                                "metric", metric.key(),
                                "calibers",
                                        List.of(existing.caliber().id(), resolved.caliber().id())));
            }
            return existing;
        }
        if (resolved.source() == CaliberResolver.Source.PERSONAL) {
            warnings.add(metric.key() + " 使用了个人口径 " + resolved.caliber().id());
        }
        String dsKey = resolved.caliber().dataset();
        var convSpec = resolved.caliber().conversion();
        if ((dsKey == null || dsKey.isBlank()) && convSpec != null) {
            Metric baseMetric = model.metric(convSpec.baseMetric()).orElseThrow();
            String baseCalId = baseMetric.defaultCaliber();
            if (baseCalId != null) {
                dsKey = model.caliber(baseCalId).orElseThrow().dataset();
            }
        }
        Dataset ds = model.dataset(dsKey).orElseThrow();
        BoundMetric b =
                new BoundMetric(
                        metric.key(), label, metric, resolved.caliber(), resolved.source(), ds);
        computed.put(metric.key(), b);
        return b;
    }

    /**
     * A metric's value in the merged CTE {@code m}: its column, or for a composite metric its
     * expression over its inputs' columns (each with {@code suffix}, e.g. the compare period).
     */
    static String value(BoundMetric bm, String m, String suffix) {
        String expression = bm.caliber().expression();
        if (expression == null) {
            return m + "." + bm.column() + suffix;
        }
        Map<String, String> inputs = new LinkedHashMap<>();
        MetricExpression.metrics(expression).forEach(k -> inputs.put(k, k + suffix));
        return new ExpressionCompiler(expression, inputs, m).compile();
    }
}
