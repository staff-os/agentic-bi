package io.staffos.modeling;

import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.SemanticModel;
import java.util.HashSet;
import java.util.Set;

/** 新草稿的独立维度名不能切断已有行权限。重用原权限维度时还须核对物理列和关联路径。 */
final class PlanRowPolicies {
    static final String NOTICE = "主表已有行权限。发布前须按原列及关联路径绑定对应的行权限维度，缺少依据时请使用已有数据集。";

    private PlanRowPolicies() {}

    static boolean required(SemanticModel model, DatasetSpec draft) {
        return model.table(draft.dataSource(), draft.base().table())
                        .filter(t -> !t.rowPolicies().isEmpty())
                        .isPresent()
                || model.datasets().stream()
                        .filter(ds -> sameSource(ds, draft))
                        .anyMatch(ds ->
                                model.rowPolicies().stream()
                                        .anyMatch(p ->
                                                ds.fieldForDimension(p.dimension()).isPresent()));
    }

    private static boolean sameSource(Dataset ds, DatasetSpec draft) {
        return !ds.key().equals(draft.key())
                && ds.dataSource().equals(draft.dataSource())
                && ds.baseTables().contains(draft.base().table());
    }

    static boolean covered(SemanticModel model, DatasetSpec draft) {
        if (!required(model, draft)) {
            return true;
        }
        if (!draft.segments().isEmpty()) {
            return false;
        }
        Set<String> outstanding = new HashSet<>();
        model.table(draft.dataSource(), draft.base().table())
                .ifPresent(t -> outstanding.addAll(t.rowPolicies().keySet()));
        var generated = SpecCompiler.dataset(draft);
        for (var original : model.datasets()) {
            if (!sameSource(original, draft)) {
                continue;
            }
            for (var policy : model.rowPolicies()) {
                var previous = original.fieldForDimension(policy.dimension()).orElse(null);
                if (previous == null) {
                    continue;
                }
                var actual = generated.fieldForDimension(policy.dimension()).orElse(null);
                if (actual == null
                        || actual.calculated()
                        || previous.calculated()
                        || !actual.expr().equals(previous.expr())
                        || !generated.baseAlias().equals(original.baseAlias())
                        || !sameLookup(original, generated, previous.alias())) {
                    return false;
                }
                outstanding.remove(policy.attribute());
            }
        }
        return outstanding.isEmpty();
    }

    private static boolean sameLookup(Dataset reference, Dataset actual, String alias) {
        if (reference.baseAlias().equals(alias)) {
            return true;
        }
        return reference.joins().stream()
                .filter(j -> j.alias().equals(alias))
                .anyMatch(expected ->
                        actual.joins().stream()
                                .anyMatch(j ->
                                        j.table().equals(expected.table())
                                                && j.alias().equals(expected.alias())
                                                && j.type() == expected.type()
                                                && j.on().replaceAll("\\s+", "")
                                                        .equals(
                                                                expected.on()
                                                                        .replaceAll("\\s+", ""))));
    }
}
