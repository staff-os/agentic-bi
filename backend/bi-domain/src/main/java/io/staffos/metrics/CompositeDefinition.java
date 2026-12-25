package io.staffos.metrics;

import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricExpression;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A metric created in metric management (atomic or composite). It joins the semantic layer when its
 * first version is approved.
 *
 * @param key metric key
 * @param name display name
 * @param synonyms names users say
 * @param description definition in plain words
 * @param domain owning domain
 * @param unit unit
 * @param format number, percent or currency
 * @param polarity which direction is good
 * @param owner responsible person
 * @param active true once its first version is approved
 * @param createdBy who created it
 * @param createdAt when
 * @param type atomic or composite
 * @param tenant the tenant it belongs to; null for definitions from before this was kept
 */
public record CompositeDefinition(
        String key,
        String name,
        List<String> synonyms,
        String description,
        String domain,
        String unit,
        String format,
        Polarity polarity,
        String owner,
        boolean active,
        String createdBy,
        Instant createdAt,
        MetricType type,
        @Nullable String tenant) {

    public CompositeDefinition {
        synonyms = synonyms == null ? List.of() : List.copyOf(synonyms);
        type = type == null ? MetricType.COMPOSITE : type;
    }

    /** The semantic-layer metric, whose default caliber is {@code caliberId}. */
    public Metric toMetric(String caliberId, @Nullable String expression) {
        List<String> dependsOn =
                type == MetricType.COMPOSITE
                        ? MetricExpression.metrics(String.valueOf(expression))
                        : List.of();
        return new Metric(
                key,
                name,
                synonyms,
                description,
                domain,
                type,
                unit,
                format,
                polarity,
                caliberId,
                owner,
                dependsOn,
                null);
    }

    /** A copy marked active. */
    public CompositeDefinition activated() {
        return new CompositeDefinition(
                key,
                name,
                synonyms,
                description,
                domain,
                unit,
                format,
                polarity,
                owner,
                true,
                createdBy,
                createdAt,
                type,
                tenant);
    }

    /**
     * Whom a metric made here belongs to. A definition stored without a tenant belongs to the owner
     * of what it is computed from, and stays shared when that is shared.
     */
    @Nullable String ownerFor(CaliberChange c, SemanticModel model) {
        if (tenant != null) {
            return tenant;
        }
        String expression = c.definition().expression();
        if (expression == null) {
            return model.owner(Owned.DATASET, c.dataset()).orElse(null);
        }
        return MetricExpression.metrics(expression).stream()
                .flatMap(k -> model.owner(Owned.METRIC, k).stream())
                .findFirst()
                .orElse(null);
    }
}
