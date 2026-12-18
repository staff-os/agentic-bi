package io.staffos.query.time;

import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.time.ResolvedTime.Period;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Resolves relative ranges against a clock, a time zone and a calendar. Weeks start on Monday.
 * "this_*" ranges run from the period start through today; "last_*" ranges are complete periods.
 * Fiscal years start in the tenant's configured month.
 */
public final class TimeResolver {
  private final Clock clock;
  private final ZoneId defaultZone;
  private final int fiscalStartMonth;

  public TimeResolver(Clock clock, ZoneId defaultZone, int fiscalStartMonth) {
    if (fiscalStartMonth < 1 || fiscalStartMonth > 12) {
      throw new IllegalArgumentException("fiscalStartMonth must be 1..12");
    }
    this.clock = clock;
    this.defaultZone = defaultZone;
    this.fiscalStartMonth = fiscalStartMonth;
  }

  /** Resolves the range and comparison periods of a time spec. */
  public ResolvedTime resolve(TimeSpec spec) {
    ZoneId zone = spec.timezone() == null ? defaultZone : ZoneId.of(spec.timezone());
    String calendar = spec.calendar() == null ? "natural" : spec.calendar();
    LocalDate today = LocalDate.now(clock.withZone(zone));
    Period p = range(spec.range(), today, "fiscal".equals(calendar));
    Map<String, Period> compare = new LinkedHashMap<>();
    for (String c : spec.compare()) {
      compare.put(c, shift(p, c));
    }
    return new ResolvedTime(p.start(), p.end(), compare, zone.getId(), calendar);
  }

  /** Today's date in the default zone. */
  public LocalDate today() {
    return LocalDate.now(clock.withZone(defaultZone));
  }

  private Period range(@Nullable TimeRange r, LocalDate today, boolean fiscal) {
    if (r == null) {
      return new Period(today.minusDays(29), today);
    }
    String relative = r.relative();
    if (relative == null) {
      return new Period(
          java.util.Objects.requireNonNull(r.start()), java.util.Objects.requireNonNull(r.end()));
    }
    Integer count = r.n();
    int n = count == null ? 1 : count;
    LocalDate weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    LocalDate monthStart = today.withDayOfMonth(1);
    LocalDate quarterStart = quarterStart(today, fiscal);
    LocalDate yearStart = yearStart(today, fiscal);
    return switch (relative) {
      case "today" -> new Period(today, today);
      case "yesterday" -> new Period(today.minusDays(1), today.minusDays(1));
      case "this_week" -> new Period(weekStart, today);
      case "last_week" -> new Period(weekStart.minusWeeks(1), weekStart.minusDays(1));
      case "last_n_days" -> new Period(today.minusDays(n), today.minusDays(1));
      case "last_n_weeks" -> new Period(weekStart.minusWeeks(n), weekStart.minusDays(1));
      case "this_month" -> new Period(monthStart, today);
      case "last_month" -> new Period(monthStart.minusMonths(1), monthStart.minusDays(1));
      case "last_n_months" -> new Period(monthStart.minusMonths(n), monthStart.minusDays(1));
      case "this_quarter" -> new Period(quarterStart, today);
      case "last_quarter" -> new Period(quarterStart.minusMonths(3), quarterStart.minusDays(1));
      case "this_year", "ytd" -> new Period(yearStart, today);
      case "last_year" -> new Period(yearStart.minusYears(1), yearStart.minusDays(1));
      default -> throw new IllegalArgumentException("Unknown range " + relative);
    };
  }

  private LocalDate yearStart(LocalDate d, boolean fiscal) {
    int startMonth = fiscal ? fiscalStartMonth : 1;
    LocalDate candidate = LocalDate.of(d.getYear(), startMonth, 1);
    return candidate.isAfter(d) ? candidate.minusYears(1) : candidate;
  }

  private LocalDate quarterStart(LocalDate d, boolean fiscal) {
    LocalDate ys = yearStart(d, fiscal);
    long months = java.time.temporal.ChronoUnit.MONTHS.between(ys, d.withDayOfMonth(1));
    return ys.plusMonths(months - months % 3);
  }

  /** The comparison period: the same span one day, week, month or year earlier. */
  public static Period shift(Period p, String compare) {
    return switch (compare) {
      case "dod" -> new Period(p.start().minusDays(1), p.end().minusDays(1));
      case "wow" -> new Period(p.start().minusWeeks(1), p.end().minusWeeks(1));
      case "mom" -> new Period(p.start().minusMonths(1), shiftEnd(p.end(), 1));
      case "yoy" -> new Period(p.start().minusYears(1), shiftEnd(p.end(), 12));
      default -> throw new IllegalArgumentException("Unknown compare " + compare);
    };
  }

  private static LocalDate shiftEnd(LocalDate end, int months) {
    boolean monthEnd = end.equals(end.with(TemporalAdjusters.lastDayOfMonth()));
    LocalDate shifted = end.minusMonths(months);
    return monthEnd ? shifted.with(TemporalAdjusters.lastDayOfMonth()) : shifted;
  }
}
