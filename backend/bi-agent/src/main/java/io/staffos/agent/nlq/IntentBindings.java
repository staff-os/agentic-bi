package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 维度必须在每一张参与查询的表上都有用户可读的绑定。 */
final class IntentBindings {
    private IntentBindings() {}

    /** 可反馈给模型进行单次修正的绑定/验证错误。 */
    static final class VerificationException extends RuntimeException {
        VerificationException(String message) {
            super(message);
        }
    }

    record TargetDatasets(List<Dataset> datasets, boolean crossFact) {}

    static Dimension resolveDimension(
            String raw, List<Dataset> datasets, SemanticModel model, Scope scope) {
        var dimension = findDimension(raw, datasets, model, scope);
        if (dimension == null) {
            throw new VerificationException("未在目标数据集中找到唯一授权维度: " + raw);
        }
        return dimension;
    }

    static @Nullable Dimension findDimension(
            String raw, List<Dataset> datasets, SemanticModel model, Scope scope) {
        var direct =
                model.dimension(raw).filter(d -> SemanticSearch.visible(model, d.domain(), scope));
        if (direct.isPresent() && boundOnAll(direct.get().key(), datasets, scope)) {
            return direct.get();
        }
        List<Dimension> byName =
                model.dimensions().stream()
                        .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                        .filter(d -> boundOnAll(d.key(), datasets, scope))
                        .filter(d ->
                                d.name().equalsIgnoreCase(raw)
                                        || d.synonyms().stream()
                                                .anyMatch(s -> s.equalsIgnoreCase(raw)))
                        .toList();
        return byName.size() == 1 ? byName.getFirst() : null;
    }

    static boolean boundOnAll(String dimKey, List<Dataset> datasets, Scope scope) {
        for (Dataset ds : datasets) {
            var field = ds.fieldForDimension(dimKey).orElse(null);
            if (field == null || field.sensitivity() > scope.clearance()) {
                return false;
            }
        }
        return !datasets.isEmpty();
    }
}
