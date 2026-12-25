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

    /** Recommends candidate metric keys for {@code question} within {@code scope}. */
    default List<String> recommendMetrics(SemanticModel model, Scope scope, String question) {
        return List.of();
    }

    /**
     * Returns sanitized fallback-code notes keyed by dimension key for {@code tenant}. Sensitive
     * columns must never appear here.
     */
    default Map<String, String> fallbackNotes(String tenant, Set<String> dimensionKeys) {
        return Map.of();
    }

    /** Empty bridge when no external discovery or value profile service is wired. */
    static ContextRecallBridge empty() {
        return new ContextRecallBridge() {};
    }
}
