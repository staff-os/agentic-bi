package io.aibi.metrics;

import io.aibi.semantic.model.Enums.MetricType;
import io.aibi.semantic.model.Enums.Polarity;
import io.aibi.semantic.model.Metric;
import io.aibi.semantic.model.MetricExpression;
import java.time.Instant;
import java.util.List;

/**
 * A composite metric created in the platform. It joins the semantic layer when its first version is
 * approved.
 *
 * @param key metric key
 * @param name display name
 * @param synonyms names users say
 * @param description definition in plain words
 * @param domain owning domain, that of its inputs
 * @param unit unit
 * @param format number, percent or currency
 * @param polarity which direction is good
 * @param owner responsible person
 * @param active true once its first version is approved
 * @param createdBy who created it
 * @param createdAt when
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
    Instant createdAt) {

  public CompositeDefinition {
    synonyms = synonyms == null ? List.of() : List.copyOf(synonyms);
  }

  /** The semantic-layer metric, whose default caliber is {@code caliberId}. */
  public Metric toMetric(String caliberId, String expression) {
    return new Metric(
        key,
        name,
        synonyms,
        description,
        domain,
        MetricType.COMPOSITE,
        unit,
        format,
        polarity,
        caliberId,
        owner,
        MetricExpression.metrics(expression));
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
        createdAt);
  }
}
