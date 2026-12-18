package io.staffos.semantic.model;

import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.CaliberStatus;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One version of how a metric is computed. Published versions are read-only; a change creates a new
 * version. Exactly one of {@code aggregation}, {@code numerator}+{@code denominator} or {@code
 * expression} is set. A composite caliber ({@code expression}) computes from other metrics' current
 * calibers and has no dataset or time field of its own.
 *
 * @param id {@code metric@vN}
 * @param metric metric key
 * @param version version number
 * @param dataset dataset key the caliber is computed on
 * @param aggregation the aggregate for additive and semi-additive calibers
 * @param numerator numerator of a ratio caliber
 * @param denominator denominator of a ratio caliber
 * @param filters predicates that are part of the definition (e.g. exclude test accounts)
 * @param timeField dataset field key used for time ranges
 * @param additivity roll-up rule
 * @param scenario where this caliber applies
 * @param effectiveFrom first day the version applies
 * @param effectiveTo last day, or null while current
 * @param status lifecycle state
 * @param approver who approved the version
 * @param expression for a composite metric: arithmetic over atomic metric keys, e.g. {@code gmv /
 *     order_cnt}
 */
public record MetricCaliber(
    String id,
    String metric,
    int version,
    String dataset,
    @Nullable Aggregation aggregation,
    @Nullable Aggregation numerator,
    @Nullable Aggregation denominator,
    List<FieldFilter> filters,
    String timeField,
    Additivity additivity,
    String scenario,
    @Nullable LocalDate effectiveFrom,
    @Nullable LocalDate effectiveTo,
    CaliberStatus status,
    @Nullable String approver,
    @Nullable String expression) {

  public MetricCaliber {
    filters = io.staffos.common.Copies.list(filters);
  }

  /** True for a composite metric's caliber. */
  public boolean isComposite() {
    return expression != null;
  }

  public boolean isRatio() {
    return numerator != null && denominator != null;
  }

  /** The same version with another status (and approver when one is given). */
  public MetricCaliber withStatus(CaliberStatus next, @Nullable String by) {
    return new MetricCaliber(
        id,
        metric,
        version,
        dataset,
        aggregation,
        numerator,
        denominator,
        filters,
        timeField,
        additivity,
        scenario,
        effectiveFrom,
        effectiveTo,
        next,
        by == null ? approver : by,
        expression);
  }

  /** A new draft version derived from this one with different filters. */
  public MetricCaliber nextDraft(int nextVersion, List<FieldFilter> nextFilters, String why) {
    return new MetricCaliber(
        metric + "@v" + nextVersion,
        metric,
        nextVersion,
        dataset,
        aggregation,
        numerator,
        denominator,
        nextFilters,
        timeField,
        additivity,
        why,
        null,
        null,
        CaliberStatus.DRAFT,
        null,
        expression);
  }

  /**
   * This version renumbered as another version of the same metric, with a new status. Used when a
   * stored change is applied to the semantic layer.
   */
  public MetricCaliber asVersion(int nextVersion, CaliberStatus nextStatus, String why) {
    return new MetricCaliber(
        metric + "@v" + nextVersion,
        metric,
        nextVersion,
        dataset,
        aggregation,
        numerator,
        denominator,
        filters,
        timeField,
        additivity,
        why,
        effectiveFrom,
        effectiveTo,
        nextStatus,
        approver,
        expression);
  }

  /** Content identity used by the conflict arbiter: everything except status and approver. */
  public String contentSignature() {
    return dataset
        + "|"
        + aggregation
        + "|"
        + numerator
        + "|"
        + denominator
        + "|"
        + filters
        + "|"
        + timeField
        + "|"
        + additivity
        + "|"
        + expression;
  }
}
