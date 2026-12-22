package io.staffos.freshness;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Which joins of a published dataset can repeat its rows because the joined table's keys stopped
 * being unique.
 *
 * @param dataset dataset key
 * @param repeated the joins, as {@link JoinKeys#signature} writes them
 * @param checkedAt last check that got through every join
 * @param attemptedAt last check, complete or not
 */
public record JoinKeyState(
    String dataset, List<String> repeated, @Nullable Instant checkedAt, Instant attemptedAt) {
  public JoinKeyState {
    repeated = List.copyOf(repeated);
  }
}
