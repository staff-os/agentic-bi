package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic bridge supplying optional multi-channel recall signals (discovery recommendations
 * and sanitized value-profile fallback notes) to {@link SemanticQueryContextPacker} without
 * coupling {@code bi-agent} to {@code bi-app}.
 */
public interface ContextRecallBridge {
    /** 按租户开启的多语言目录候选，调用方还需核对当前可见范围。 */
    default List<String> multilingual(SemanticModel model, Scope scope, String text) {
        return List.of();
    }

    /** Recommends candidate metric keys for {@code question} within {@code scope}. */
    default List<String> recommendMetrics(SemanticModel model, Scope scope, String question) {
        return List.of();
    }

    /** 必须传入本轮已限定的模型和完整用户权限，防止相同维度跨来源复用。 */
    default Map<String, String> fallbackNotes(
            SemanticModel model, Scope scope, Set<String> dimensionKeys) {
        return Map.of();
    }

    /** 示例仅用于提示。部署的外发策略还须独立许可，并在当前范围内重新试编译。 */
    default boolean allowsExample(
            SemanticModel model, Scope scope, io.staffos.query.protocol.SemanticQuery query) {
        return true;
    }

    /** Empty bridge when no external discovery or value profile service is wired. */
    static ContextRecallBridge empty() {
        return new ContextRecallBridge() {};
    }
}
