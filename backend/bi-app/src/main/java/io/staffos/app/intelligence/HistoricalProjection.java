package io.staffos.app.intelligence;

import static io.staffos.app.intelligence.OntologyPaths.hidden;
import static io.staffos.app.intelligence.OntologyPaths.invalid;
import static io.staffos.app.intelligence.OntologyPaths.ref;
import static io.staffos.app.intelligence.OntologyPaths.resolve;

import io.staffos.common.Scope;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.semantic.model.OntologyAsset;
import io.staffos.semantic.model.OntologyAsset.OntologyKeyPair;
import io.staffos.semantic.model.OntologyAsset.OntologyRelation;
import io.staffos.semantic.model.OntologyAsset.Ref;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * 核对每份事实到同一个已发布目标的完整路径。每个分支只增加自己的关联，
 * 原编译器按各自口径和业务日期独立汇总，再按共同属性合并。不连接事实明细。
 */
public record HistoricalProjection(
        SemanticModel view, List<Ref> references, List<String> descriptions) {
    public HistoricalProjection {
        references = List.copyOf(references);
        descriptions = List.copyOf(descriptions);
    }

    static HistoricalProjection compose(
            OntologyPaths paths,
            PermissionEngine permissions,
            SemanticModel model,
            Scope scope,
            List<OntologyAsset> objects,
            List<Ref> relations,
            List<String> datasets,
            String group,
            @Nullable String asOf) {
        if (group == null || group.isBlank() || objects.isEmpty() || relations.isEmpty()) {
            throw invalid("MISSING_CONDITIONS", "请为每份事实指定归属关系和共同分组属性");
        }
        var sources = new LinkedHashMap<Ref, OntologyAsset>();
        for (var object : objects) {
            var key = ref(object);
            sources.putIfAbsent(key, resolve(model, scope, key, datasets));
        }
        if (sources.size() != relations.size()
                || sources.values().stream().map(OntologyAsset::dataset).distinct().count()
                        != sources.size()) {
            throw invalid("AMBIGUOUS_OBJECT", "每个独立事实只能选择一条明确的归属关系");
        }
        var links = links(model, scope, relations, datasets, sources);
        var refs = new LinkedHashSet<Ref>();
        var descriptions = new ArrayList<String>();
        var view = model;
        for (var source : sources.values()) {
            var link = links.get(ref(source));
            var relation = Objects.requireNonNull(link.relation());
            var target = resolve(model, scope, relation.target(), datasets);
            if (!OntologyPaths.allowed(model, scope, target, group)) {
                throw hidden();
            }
            // 始终在同一份原始发布快照上核验证据，不使用先前分支临时注入的字段或关联。
            var binding = paths.bind(model, scope, link, asOf);
            paths.requireCertified(model, scope, link, asOf);
            view = binding.apply(view, group, scope, permissions);
            refs.add(ref(link));
            refs.add(relation.target());
            String prefix = sources.size() == 1 ? "" : source.label() + " · ";
            descriptions.add(
                    prefix
                            + link.label()
                            + " · "
                            + switch (relation.timeBinding().mode()) {
                                case AT_EVENT -> "按业务发生时间归属";
                                case AS_OF -> "按 " + asOf + " 的归属";
                                case STATIC -> "按固定关系";
                                case VERSION_KEY -> "按版本键归属";
                            });
        }
        return new HistoricalProjection(view, List.copyOf(refs), descriptions);
    }

    private static Map<Ref, OntologyAsset> links(
            SemanticModel model,
            Scope scope,
            List<Ref> selections,
            List<String> datasets,
            Map<Ref, OntologyAsset> sources) {
        Map<Ref, OntologyAsset> links = new LinkedHashMap<>();
        OntologyRelation first = null;
        for (var selected : selections) {
            var link = resolve(model, scope, selected, datasets);
            var relation = link.relation();
            if (relation == null || !sources.containsKey(relation.source())) {
                throw hidden();
            }
            if (links.putIfAbsent(relation.source(), link) != null) {
                throw invalid("AMBIGUOUS_OBJECT", "同一事实出现多条归属关系，请明确角色");
            }
            if (first != null && !aligned(first, relation)) {
                throw invalid("GRAIN_MISMATCH", "跨事实归属需要同一目标修订、目标键组、有效期和时间模式");
            }
            first = relation;
        }
        return links;
    }

    private static boolean aligned(OntologyRelation left, OntologyRelation right) {
        var a = left.timeBinding();
        var b = right.timeBinding();
        return left.target().equals(right.target())
                && a.mode() == b.mode()
                && Objects.equals(a.validFrom(), b.validFrom())
                && Objects.equals(a.validTo(), b.validTo())
                && Objects.equals(a.precision(), b.precision())
                && Objects.equals(a.zone(), b.zone())
                && targetKeys(left).equals(targetKeys(right));
    }

    private static List<String> targetKeys(OntologyRelation relation) {
        return relation.keyPairs().stream().map(OntologyKeyPair::to).sorted().toList();
    }
}
