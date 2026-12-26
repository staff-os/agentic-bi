package io.staffos.app.intelligence;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 目录只给管理入口返回语义字段，隐藏物理映射和无权使用的依赖。 */
public record OntologyCatalog(
        List<OntologyAsset> assets,
        List<OntologyGovernance.OntologyDraft> drafts,
        List<OntologyDataset> datasets) {

    public record OntologyField(
            String key, String name, SemanticType semanticType, String dataType) {}

    public record OntologyMetric(String key, String name) {}

    public record OntologyDataset(
            String key,
            String name,
            String domain,
            String grain,
            List<OntologyField> fields,
            List<OntologyMetric> metrics) {}

    static List<OntologyDataset> datasets(SemanticModel model, Scope scope) {
        var metrics =
                model.metrics().stream()
                        .filter(m -> SemanticSearch.queryable(model, m, scope))
                        .toList();
        return model.datasets().stream()
                .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                .map(d ->
                        new OntologyDataset(
                                d.key(),
                                d.name(),
                                d.domain(),
                                d.grain(),
                                d.fields().stream()
                                        .filter(f -> fieldVisible(model, f, scope))
                                        .map(f ->
                                                new OntologyField(
                                                        f.key(),
                                                        f.description(),
                                                        f.semanticType(),
                                                        f.dataType()))
                                        .toList(),
                                metrics.stream()
                                        .filter(m ->
                                                model.datasetsOf(m.key()).equals(List.of(d.key()))
                                                        && m.domain().equals(d.domain()))
                                        .map(m -> new OntologyMetric(m.key(), m.name()))
                                        .toList()))
                .toList();
    }

    static void requireAccess(Scope scope) {
        if (!scope.isAdmin() && !scope.hasRole(Scope.DATA_STEWARD)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅限数据管理员和租户管理员");
        }
    }

    static boolean fieldVisible(SemanticModel model, Dataset.DatasetField field, Scope scope) {
        return field.sensitivity() <= scope.clearance()
                && (field.dimension() == null
                        || model.dimension(field.dimension())
                                .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                                .isPresent());
    }

    private static boolean readable(
            SemanticModel model, Dataset ds, @Nullable String key, Scope scope) {
        return key == null || ds.field(key).filter(f -> fieldVisible(model, f, scope)).isPresent();
    }

    static boolean visible(SemanticModel model, Scope scope, OntologyAsset asset) {
        return visible(model, scope, asset, 0);
    }

    private static boolean visible(
            SemanticModel model, Scope scope, OntologyAsset asset, int depth) {
        // 最长有效引用路径为关系、事件、对象。未知端点一律隐藏。
        if (depth > 2
                || asset.domain() == null
                || !SemanticSearch.visible(model, asset.domain(), scope)) {
            return false;
        }
        for (String m : asset.metricRefs()) {
            if (model.metric(m)
                    .filter(metric -> SemanticSearch.queryable(model, metric, scope))
                    .isEmpty()) {
                return false;
            }
        }
        var r = asset.relation();
        if (r != null && (r.source() == null || r.target() == null || r.timeBinding() == null)) {
            return false;
        }
        for (var ref : asset.references()) {
            if (ref.id() == null) {
                return false;
            }
            var end = model.ontologyAsset(ref.id()).orElse(null);
            if (end == null || !visible(model, scope, end, depth + 1)) {
                return false;
            }
        }
        return visibleBindings(model, scope, asset);
    }

    private static boolean visibleBindings(SemanticModel model, Scope scope, OntologyAsset asset) {
        var r = asset.relation();
        if (r != null) {
            var source =
                    model.ontologyAsset(r.source().id())
                            .map(OntologyAsset::dataset)
                            .flatMap(model::dataset)
                            .orElse(null);
            var target =
                    model.ontologyAsset(r.target().id())
                            .map(OntologyAsset::dataset)
                            .flatMap(model::dataset)
                            .orElse(null);
            if (source == null || target == null) {
                return false;
            }
            var t = r.timeBinding();
            return r.keyPairs().stream()
                            .allMatch(p ->
                                    readable(model, source, p.from(), scope)
                                            && readable(model, target, p.to(), scope))
                    && readable(model, source, t.factTime(), scope)
                    && readable(model, target, t.validFrom(), scope)
                    && readable(model, target, t.validTo(), scope);
        }
        var ds = asset.dataset() == null ? null : model.dataset(asset.dataset()).orElse(null);
        return ds != null
                && SemanticSearch.visible(model, ds.domain(), scope)
                && asset.identityFields().stream().allMatch(k -> readable(model, ds, k, scope))
                && asset.properties().stream().allMatch(p -> readable(model, ds, p.field(), scope))
                && readable(model, ds, asset.occurredAt(), scope);
    }
}
