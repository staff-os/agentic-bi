package io.staffos.agent.nlq;

import io.staffos.query.time.ResolvedTime;
import io.staffos.query.time.TimeResolver;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import org.jspecify.annotations.Nullable;

/**
 * A period given by its first and last day.
 *
 * @param start first day, inclusive
 * @param end last day, inclusive
 */
public record Dates(LocalDate start, LocalDate end) {

  /** In words that name the year, so a saved question keeps meaning the same days. */
  public String label() {
    if (start.equals(end)) {
      return day(start);
    }
    if (start.getDayOfMonth() == 1 && monthEnd(end)) {
      if (start.getMonthValue() == 1
          && end.getMonthValue() == 12
          && start.getYear() == end.getYear()) {
        return start.getYear() + "年";
      }
      return sameMonth() ? month(start) : month(start) + "至" + month(end);
    }
    return day(start) + "至" + day(end);
  }

  /** The comparison that looks at the period just before; null when the engine has none. */
  @Nullable String previous(LocalDate today) {
    if (start.equals(end)) {
      return "dod";
    }
    boolean open = end.equals(today);
    if (start.getDayOfMonth() == 1 && sameMonth() && (open || monthEnd(end))) {
      return "mom";
    }
    LocalDate sunday = start.plusDays(6);
    boolean week = end.equals(sunday) || open && end.isBefore(sunday);
    return start.getDayOfWeek() == DayOfWeek.MONDAY && week ? "wow" : null;
  }

  /** The same period one day, week, month or year earlier. */
  Dates shifted(String compare) {
    ResolvedTime.Period p = TimeResolver.shift(new ResolvedTime.Period(start, end), compare);
    return new Dates(p.start(), p.end());
  }

  /** The grain a trend over this period reads best in. */
  String grain() {
    long days = end.toEpochDay() - start.toEpochDay() + 1;
    return days <= 31 ? "day" : days <= 92 ? "week" : "month";
  }

  private boolean sameMonth() {
    return start.getYear() == end.getYear() && start.getMonth() == end.getMonth();
  }

  private static boolean monthEnd(LocalDate d) {
    return d.equals(d.with(TemporalAdjusters.lastDayOfMonth()));
  }

  private static String month(LocalDate d) {
    return d.getYear() + "年" + d.getMonthValue() + "月";
  }

  private static String day(LocalDate d) {
    return month(d) + d.getDayOfMonth() + "日";
  }
}
