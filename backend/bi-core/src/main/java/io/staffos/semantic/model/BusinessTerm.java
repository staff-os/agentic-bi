package io.staffos.semantic.model;

import org.jspecify.annotations.Nullable;

/**
 * Another word for a metric, a dimension or a dimension value, in use while it is in the model.
 * Taking it back removes it; who added and removed it is on its settlement card.
 *
 * @param id id of the settlement card it came from
 * @param tenant the tenant whose users say it; null when every tenant shares it
 * @param kind what it names
 * @param target metric or dimension key
 * @param value the canonical dimension value, for {@link Kind#VALUE} only
 * @param text the word
 */
public record BusinessTerm(
    String id,
    @Nullable String tenant,
    Kind kind,
    String target,
    @Nullable String value,
    String text) {

  /** What a term names. */
  public enum Kind {
    METRIC,
    DIMENSION,
    VALUE
  }

  /** Whether users of the tenant may say or see it. */
  public boolean visibleTo(String viewer) {
    return tenant == null || tenant.equals(viewer);
  }

  /** The same term for every tenant. */
  public BusinessTerm shared() {
    return new BusinessTerm(id, null, kind, target, value, text);
  }
}
