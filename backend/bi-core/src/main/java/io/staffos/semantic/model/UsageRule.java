package io.staffos.semantic.model;

import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What a tenant wants its users to know when they look at certain figures. A rule never changes a
 * figure: it stands next to it, or stands in for it.
 *
 * @param id rule id
 * @param tenant the tenant that wrote it; nobody else sees it
 * @param text what to tell the reader
 * @param metrics metric keys it is about; empty for any metric
 * @param dimensions dimension keys it is about, as a split or a filter; empty for any query
 * @param from first day of the data it is about; null for no start
 * @param to last day of the data it is about; null for no end
 * @param level how strongly it is said
 * @param updatedBy who wrote the current text
 */
public record UsageRule(
    String id,
    String tenant,
    String text,
    List<String> metrics,
    List<String> dimensions,
    @Nullable LocalDate from,
    @Nullable LocalDate to,
    Level level,
    String updatedBy) {

  /** How strongly a rule is said, the strongest first. */
  public enum Level {
    /** No figure is given, only the reason. */
    BLOCK,
    /** Shown above the figures, and in everything made from them. */
    WARN,
    /** Shown below the figures. */
    NOTE
  }

  public UsageRule {
    metrics = io.staffos.common.Copies.list(metrics);
    dimensions = io.staffos.common.Copies.list(dimensions);
  }
}
