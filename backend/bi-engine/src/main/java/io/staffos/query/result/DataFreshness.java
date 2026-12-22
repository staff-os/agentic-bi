package io.staffos.query.result;

import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/**
 * How current one dataset behind a result is.
 *
 * @param dataset dataset key
 * @param name dataset display name
 * @param latest latest date found in the dataset, if known
 * @param status FRESH, LATE, UNKNOWN or UNDECLARED
 * @param note why it is late or unknown, for the user; null when fresh or undeclared
 * @param repeatedKeys the query joins a table whose keys are no longer unique, so sums may be too
 *     large
 */
public record DataFreshness(
    String dataset,
    String name,
    @Nullable LocalDate latest,
    String status,
    @Nullable String note,
    boolean repeatedKeys) {

  public DataFreshness(
      String dataset,
      String name,
      @Nullable LocalDate latest,
      String status,
      @Nullable String note) {
    this(dataset, name, latest, status, note, false);
  }

  /** The same, for a query that joins a table with repeated keys. */
  public DataFreshness withRepeatedKeys() {
    return new DataFreshness(dataset, name, latest, status, note, true);
  }

  /** The data is behind its declared update time. */
  public boolean late() {
    return "LATE".equals(status);
  }
}
