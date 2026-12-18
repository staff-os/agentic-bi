package io.staffos.monitor;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Set;

/** The period an alert checks: yesterday, last week or last month. */
public enum Grain {
  DAY("yesterday", "昨天", Set.of("dod", "wow", "yoy")),
  WEEK("last_week", "上周", Set.of("wow", "yoy")),
  MONTH("last_month", "上月", Set.of("mom", "yoy"));

  private final String relative;
  private final String phrase;
  private final Set<String> compares;

  Grain(String relative, String phrase, Set<String> compares) {
    this.relative = relative;
    this.phrase = phrase;
    this.compares = compares;
  }

  /** The relative time range of the semantic query protocol. */
  public String relative() {
    return relative;
  }

  /** How the period reads in a sentence. */
  public String phrase() {
    return phrase;
  }

  /** Comparisons that make sense for this period. */
  public Set<String> compares() {
    return compares;
  }

  /** Checks run on the day after the period ends: daily, Mondays, the 1st. */
  public Cadence cadence(LocalTime time) {
    return switch (this) {
      case DAY -> Cadence.daily(time);
      case WEEK -> Cadence.weekly(List.of(DayOfWeek.MONDAY), time);
      case MONTH -> Cadence.monthly(1, time);
    };
  }

  /** First and last day of the period checked on {@code today}. */
  public LocalDate[] period(LocalDate today) {
    return switch (this) {
      case DAY -> new LocalDate[] {today.minusDays(1), today.minusDays(1)};
      case WEEK -> {
        LocalDate start =
            today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1);
        yield new LocalDate[] {start, start.plusDays(6)};
      }
      case MONTH -> {
        LocalDate start = today.withDayOfMonth(1).minusMonths(1);
        yield new LocalDate[] {start, start.with(TemporalAdjusters.lastDayOfMonth())};
      }
    };
  }
}
