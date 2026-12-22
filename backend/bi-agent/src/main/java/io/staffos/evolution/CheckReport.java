package io.staffos.evolution;

import java.time.Instant;
import java.util.List;

/**
 * What a change would do to questions the tenant is known to ask. Both lists are written for the
 * steward; the counts let the page show them without repeating the questions.
 *
 * @param modelVersion semantic model it was computed against
 * @param blockers why the change cannot go live
 * @param warnings what a steward has to accept, with a reason, before it goes live
 * @param total questions with a known right reading that were compared
 * @param covering how many of them contain the new words
 * @param fixed how many are read right only after the change
 * @param broken questions read right before and not after
 * @param changed questions read differently, though neither reading is known to be right
 * @param checkedAt when
 */
public record CheckReport(
    long modelVersion,
    List<String> blockers,
    List<String> warnings,
    int total,
    int covering,
    int fixed,
    List<Case> broken,
    List<Case> changed,
    Instant checkedAt) {
  public CheckReport {
    blockers = io.staffos.common.Copies.list(blockers);
    warnings = io.staffos.common.Copies.list(warnings);
    broken = io.staffos.common.Copies.list(broken);
    changed = io.staffos.common.Copies.list(changed);
  }

  /**
   * One question whose reading changes.
   *
   * @param question the words
   * @param before how it is read today
   * @param after how it would be read
   */
  public record Case(String question, String before, String after) {}

  /** Whether a steward who read {@code earlier} has seen everything this one says. */
  boolean sameAs(CheckReport earlier) {
    return blockers.equals(earlier.blockers)
        && warnings.equals(earlier.warnings)
        && broken.equals(earlier.broken)
        && changed.equals(earlier.changed);
  }
}
