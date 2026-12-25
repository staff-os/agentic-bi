package io.staffos.agent;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.List;

/** 问题涉及尚未关联的表时，为数据管理员推荐关联。只给建议，不改模型，也不影响本次取数。 */
@FunctionalInterface
public interface RelationAdvice {
    /** 可以直接附在追问前面的说明；没有建议时为空。 */
    String of(Scope scope, List<String> datasets, String question);

    /** 附上建议的追问。 */
    default ParseOutcome.Clarify added(
            ParseOutcome.Clarify c, String message, SemanticModel model, Scope scope) {
        List<String> datasets =
                new SemanticSearch()
                        .mentions(model, message, scope).stream()
                                .filter(h -> h.kind() == SemanticSearch.Kind.METRIC)
                                .flatMap(h -> model.datasetsOf(h.key()).stream())
                                .distinct()
                                .toList();
        String advice = "";
        if (!datasets.isEmpty()) {
            try {
                advice = of(scope, datasets, message);
            } catch (RuntimeException e) {
                // 建议只是补充，数据源暂时不可用时照常追问。
                advice = "";
            }
        }
        return advice.isEmpty()
                ? c
                : new ParseOutcome.Clarify(
                        advice + c.question(),
                        c.kind(),
                        c.text(),
                        c.options(),
                        c.modelMayAnswer(),
                        c.recall(),
                        c.reason());
    }
}
