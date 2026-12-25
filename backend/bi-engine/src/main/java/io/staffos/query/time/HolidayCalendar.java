package io.staffos.query.time;

import io.staffos.common.Copies;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.time.ResolvedTime.Period;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The public holidays and make-up workdays of the years an administrator has imported. Nothing is
 * derived for other years: which days are off is announced year by year.
 *
 * @param years years with a calendar
 * @param days the announced days; every other day follows the week
 */
public record HolidayCalendar(Set<Integer> years, List<Day> days) {
    /** No year imported. */
    public static final HolidayCalendar NONE = new HolidayCalendar(Set.of(), List.of());

    /**
     * One announced day.
     *
     * @param year the year whose announcement names it; New Year may begin in December before
     * @param date the day
     * @param off true for a day off, false for a weekend day worked instead
     * @param name the holiday, or several joined by 、 when they share the days
     */
    public record Day(int year, LocalDate date, boolean off, String name) {
        boolean of(String holiday) {
            return List.of(name.split("、")).contains(holiday);
        }
    }

    public HolidayCalendar {
        years = Copies.set(years);
        days = Copies.list(days);
    }

    /** Whether the calendar of a year has been imported. */
    public boolean has(int year) {
        return years.contains(year);
    }

    /** The first year of a period without a calendar, or null when all have one. */
    public @Nullable Integer missing(Period p) {
        for (int y = p.start().getYear(); y <= p.end().getYear(); y++) {
            if (!has(y)) {
                return y;
            }
        }
        return null;
    }

    /** The days off of a holiday in a year; null when that year does not have it. */
    public @Nullable Period holiday(String name, int year) {
        List<LocalDate> off =
                days.stream()
                        .filter(d -> d.year() == year && d.off() && d.of(name))
                        .map(Day::date)
                        .sorted()
                        .toList();
        return off.isEmpty() ? null : new Period(off.getFirst(), off.getLast());
    }

    /**
     * The days of a period that are of a kind: {@link TimeSpec#WORKDAY}, {@link TimeSpec#OFFDAY} or
     * {@link TimeSpec#HOLIDAY}.
     */
    public List<LocalDate> days(String kind, Period p) {
        Map<LocalDate, Boolean> announced = new HashMap<>();
        days.forEach(d -> announced.put(d.date(), d.off()));
        List<LocalDate> out = new ArrayList<>();
        for (LocalDate d = p.start(); !d.isAfter(p.end()); d = d.plusDays(1)) {
            Boolean off = announced.get(d);
            boolean weekend = d.getDayOfWeek().compareTo(DayOfWeek.FRIDAY) > 0;
            boolean free = off == null ? weekend : off;
            boolean match =
                    switch (kind) {
                        case TimeSpec.WORKDAY -> !free;
                        case TimeSpec.OFFDAY -> free;
                        case TimeSpec.HOLIDAY -> Boolean.TRUE.equals(off);
                        default ->
                                throw new IllegalArgumentException("Unknown kind of day " + kind);
                    };
            if (match) {
                out.add(d);
            }
        }
        return out;
    }
}
