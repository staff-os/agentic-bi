package io.staffos.agent.nlq;

import io.staffos.query.protocol.TimeSpec;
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
 * @param holiday the holiday these days are, or null
 */
public record Dates(LocalDate start, LocalDate end, @Nullable Holiday holiday) {
    /**
     * A holiday of a year.
     *
     * @param name its name, e.g. 国庆节
     * @param lastYear the same holiday a year earlier, as many days of it; null when not known
     */
    public record Holiday(String name, int year, @Nullable Dates lastYear) {}

    public Dates(LocalDate start, LocalDate end) {
        this(start, end, null);
    }

    /** The days as a query range; a holiday brings the days 同比 compares with. */
    public TimeSpec.TimeRange range() {
        Dates before = holiday == null ? null : holiday.lastYear();
        return before == null
                ? TimeSpec.TimeRange.absolute(start, end)
                : new TimeSpec.TimeRange(
                        null, null, start, end, new TimeSpec.Span(before.start(), before.end()));
    }

    /** The days of a query range, or null when it is a relative one. */
    static @Nullable Dates of(TimeSpec.@Nullable TimeRange r) {
        LocalDate start = r == null ? null : r.start();
        LocalDate end = r == null ? null : r.end();
        if (start == null || end == null) {
            return null;
        }
        TimeSpec.Span before = r.lastYear();
        return new Dates(
                start,
                end,
                before == null
                        ? null
                        : new Holiday(
                                "", start.getYear(), new Dates(before.start(), before.end())));
    }

    /** The label with the days of a holiday spelled out. */
    String shown() {
        return holiday == null || holiday.name().isEmpty()
                ? label()
                : label()
                        + "（"
                        + new Dates(start, end).label().replace(start.getYear() + "年", "")
                        + "）";
    }

    /** In words that name the year, so a saved question keeps meaning the same days. */
    public String label() {
        if (holiday != null && !holiday.name().isEmpty()) {
            return holiday.year() + "年" + holiday.name() + "期间";
        }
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

    /** The comparison that looks at the period just before. */
    public String previous(LocalDate today) {
        if (holiday != null) {
            return TimeSpec.POP;
        }
        if (start.equals(end)) {
            return "dod";
        }
        boolean open = end.equals(today);
        if (start.getDayOfMonth() == 1 && sameMonth() && (open || monthEnd(end))) {
            return "mom";
        }
        LocalDate sunday = start.plusDays(6);
        boolean week = end.equals(sunday) || open && end.isBefore(sunday);
        return start.getDayOfWeek() == DayOfWeek.MONDAY && week ? "wow" : TimeSpec.POP;
    }

    /** The same period one day, week, month or year earlier. */
    Dates shifted(String compare) {
        Dates before = holiday == null ? null : holiday.lastYear();
        if ("yoy".equals(compare) && before != null) {
            return before;
        }
        ResolvedTime.Period p = TimeResolver.shift(new ResolvedTime.Period(start, end), compare);
        return new Dates(p.start(), p.end());
    }

    /** The grain a trend over this period reads best in. */
    String grain() {
        long days = end.toEpochDay() - start.toEpochDay() + 1;
        return days <= 31 ? "day" : days <= 92 ? "week" : "month";
    }

    boolean sameDays(Dates other) {
        return start.equals(other.start) && end.equals(other.end);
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
