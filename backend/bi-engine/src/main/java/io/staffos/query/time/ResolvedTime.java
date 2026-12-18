package io.staffos.query.time;

import java.time.LocalDate;
import java.util.Map;

/**
 * Absolute dates a relative range resolved to, written into the result's lineage so the same
 * numbers can be reproduced later.
 *
 * @param start first day, inclusive
 * @param end last day, inclusive
 * @param compare comparison periods by name (wow, mom, ...)
 * @param timezone zone used to resolve "today"
 * @param calendar natural or fiscal
 */
public record ResolvedTime(
    LocalDate start, LocalDate end, Map<String, Period> compare, String timezone, String calendar) {

  public ResolvedTime {
    compare = io.staffos.common.Copies.map(compare);
  }

  /**
   * A closed date range.
   *
   * @param start first day
   * @param end last day
   */
  public record Period(LocalDate start, LocalDate end) {}
}
