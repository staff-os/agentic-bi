package io.staffos.modeling;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What the last check of a published dataset against its data found.
 *
 * @param dataset dataset key
 * @param findings differences found
 * @param ignored ids of findings a steward decided to leave
 * @param checkedAt when the last complete check ran
 * @param attemptedAt when the last check ran, complete or not
 */
public record ReviewState(
    String dataset,
    List<Finding> findings,
    List<String> ignored,
    @Nullable Instant checkedAt,
    Instant attemptedAt) {
  public ReviewState {
    findings = List.copyOf(findings);
    ignored = List.copyOf(ignored);
  }

  /** What differs. */
  public enum Kind {
    /** A column now holds another kind of value. */
    TYPE,
    /** A dimension has a value its list does not know. */
    VALUE
  }

  /**
   * One difference between the published dataset and the data.
   *
   * @param kind what differs
   * @param target field key for a type, dimension key for a value
   * @param name display name of the target
   * @param was the type when modeled; empty for a value
   * @param now the type today, or the new value
   */
  public record Finding(Kind kind, String target, String name, String was, String now) {
    /** Stays the same while the difference is the same. */
    public String id() {
      return kind + "|" + target + "|" + now;
    }
  }
}
