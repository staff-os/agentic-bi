package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 仅核对已声明的排除语义。不能因为存在一个反义词就擅自推断其余取值的业务范围。 */
record MemberComplement(String field, String value) {
    static @Nullable MemberComplement resolve(
            String text, SemanticModel model, Scope scope, List<String> measures) {
        if (text.isBlank() || measures.isEmpty()) {
            return null;
        }
        var visible = model.forTenant(scope.tenant());
        var datasets =
                measures.stream().flatMap(k -> visible.datasetsOf(k).stream()).distinct().toList();
        if (datasets.isEmpty()
                || measures.stream()
                        .anyMatch(k ->
                                visible.metric(k)
                                        .filter(m -> SemanticSearch.queryable(visible, m, scope))
                                        .isEmpty())) {
            return null;
        }
        MemberComplement found = null;
        for (var d : visible.dimensions()) {
            if (!SemanticSearch.visible(visible, d.domain(), scope)
                    || !datasets.stream()
                            .allMatch(k ->
                                    visible.dataset(k)
                                            .flatMap(ds -> ds.fieldForDimension(d.key()))
                                            .filter(f ->
                                                    f.sensitivity() < 2
                                                            && f.sensitivity() <= scope.clearance())
                                            .isPresent())) {
                continue;
            }
            if (d.findValue(text).isPresent()) {
                return null;
            }
            for (var entry : d.values()) {
                if (entry.excludedBy().stream().anyMatch(w -> w.equalsIgnoreCase(text))) {
                    if (found != null) {
                        return null;
                    }
                    found = new MemberComplement(d.key(), entry.value());
                }
            }
        }
        return found;
    }
}
