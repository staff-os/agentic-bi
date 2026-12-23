package io.staffos.metrics;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.MetricCaliber;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A caliber version proposed through metric management. Drafts and versions under review live only
 * here; approved versions are also applied to the semantic layer (and re-applied at startup).
 *
 * @param caliberId {@code metric@vN}
 * @param metric metric key
 * @param version version number
 * @param dataset dataset the caliber computes on; empty for a composite metric
 * @param definition how it computes
 * @param reason why the change is made
 * @param status lifecycle state
 * @param proposedBy who wrote it
 * @param proposedAt when it was first saved
 * @param submittedAt when it was last submitted for review
 * @param reviewedBy who last approved or rejected it
 * @param reviewedAt when
 * @param reviewComment the reviewer's comment; required on rejection
 * @param replay the test run saved when it was submitted
 * @param updatedAt last change, for optimistic updates
 * @param tenant the tenant whose steward proposed it, not part of the API; null for versions from
 *     before this was kept
 */
public record CaliberChange(
    String caliberId,
    String metric,
    int version,
    String dataset,
    Definition definition,
    String reason,
    Status status,
    String proposedBy,
    Instant proposedAt,
    @Nullable Instant submittedAt,
    @Nullable String reviewedBy,
    @Nullable Instant reviewedAt,
    @Nullable String reviewComment,
    @Nullable Replay replay,
    Instant updatedAt,
    @JsonIgnore @Nullable String tenant) {

  /** Lifecycle of a proposed version. A rejected version goes back to draft with the comment. */
  public enum Status {
    DRAFT,
    REVIEW,
    ACTIVE,
    RETIRED
  }

  /** True while it can still change: a draft or a version under review. */
  /** 评审试编译和批准发布共用同一份口径定义。 */
  MetricCaliber activeFor(String approver) {
    return definition.toCaliber(metric, version, dataset, reason, CaliberStatus.ACTIVE, approver);
  }

  public boolean open() {
    return status == Status.DRAFT || status == Status.REVIEW;
  }

  /** A copy with a new definition and reason. */
  public CaliberChange edited(Definition next, String why, Instant at) {
    return new CaliberChange(
        caliberId,
        metric,
        version,
        dataset,
        next,
        why,
        status,
        proposedBy,
        proposedAt,
        submittedAt,
        reviewedBy,
        reviewedAt,
        reviewComment,
        null,
        at,
        tenant);
  }

  /** A copy moved to review with its test run. */
  public CaliberChange submitted(Replay run, Instant at) {
    return new CaliberChange(
        caliberId,
        metric,
        version,
        dataset,
        definition,
        reason,
        Status.REVIEW,
        proposedBy,
        proposedAt,
        at,
        reviewedBy,
        reviewedAt,
        reviewComment,
        run,
        at,
        tenant);
  }

  /** A copy with a new status, as decided by {@code by}. */
  public CaliberChange decided(Status next, String by, @Nullable String comment, Instant at) {
    return new CaliberChange(
        caliberId,
        metric,
        version,
        dataset,
        definition,
        reason,
        next,
        proposedBy,
        proposedAt,
        submittedAt,
        by,
        at,
        comment,
        replay,
        at,
        tenant);
  }

  /** A copy back in draft, keeping who last reviewed it. */
  public CaliberChange withdrawn(Instant at) {
    return new CaliberChange(
        caliberId,
        metric,
        version,
        dataset,
        definition,
        reason,
        Status.DRAFT,
        proposedBy,
        proposedAt,
        submittedAt,
        reviewedBy,
        reviewedAt,
        reviewComment,
        replay,
        at,
        tenant);
  }
}
