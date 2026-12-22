package io.staffos.evolution;

import io.staffos.common.Scope;

/** Hands caliber changes over to metric management, which drafts, replays and reviews them. */
public interface CaliberProposals {

  /** Where a handed-over change stands. */
  enum Progress {
    /** Being written or reviewed. */
    OPEN,
    /** Approved. */
    ADOPTED,
    /** Its draft was deleted. */
    DROPPED
  }

  /**
   * A condition to add to a metric's current caliber.
   *
   * @param metric metric key
   * @param dimension dimension the condition is on
   * @param op filter operator
   * @param value value compared with
   */
  record Condition(String metric, String dimension, String op, String value) {}

  /** Whether the metric's current caliber already has the condition. */
  boolean includes(Condition condition);

  /** Starts a draft in the steward's name; returns its caliber id. */
  String draft(Scope steward, Condition condition, String reason);

  /** Deletes a draft just started by the steward. */
  void discard(Scope steward, String caliber);

  Progress progress(String caliber);
}
