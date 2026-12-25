package io.staffos.monitor;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * When something runs: every day, on some weekdays, or on one day of the month, at a time of day.
 *
 * @param every day, week or month
 * @param days weekdays for weekly runs, in week order
 * @param dayOfMonth day of the month for monthly runs (1-28)
 * @param time time of day
 */
public record Cadence(Every every, List<DayOfWeek> days, int dayOfMonth, LocalTime time) {

    /** How often. */
    public enum Every {
        DAY,
        WEEK,
        MONTH
    }

    public Cadence {
        days = days.stream().distinct().sorted().toList();
        time = time.withSecond(0).withNano(0);
    }

    public static Cadence daily(LocalTime time) {
        return new Cadence(Every.DAY, List.of(), 1, time);
    }

    public static Cadence weekly(List<DayOfWeek> days, LocalTime time) {
        return new Cadence(Every.WEEK, days, 1, time);
    }

    public static Cadence monthly(int day, LocalTime time) {
        return new Cadence(Every.MONTH, List.of(), day, time);
    }

    /** A Spring cron expression (seconds first). */
    public String cron() {
        String hm = "0 " + time.getMinute() + " " + time.getHour() + " ";
        return switch (every) {
            case DAY -> hm + "* * *";
            case WEEK ->
                    hm
                            + "* * "
                            + days.stream()
                                    .map(d ->
                                            d.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
                                                    .toUpperCase(Locale.ROOT))
                                    .collect(Collectors.joining(","));
            case MONTH -> hm + dayOfMonth + " * *";
        };
    }

    /** How it reads in the interface, e.g. {@code 每周一、三 09:00}. */
    public String label() {
        String at = String.format(Locale.ROOT, "%02d:%02d", time.getHour(), time.getMinute());
        return switch (every) {
            case DAY -> "每天 " + at;
            case WEEK ->
                    "每周"
                            + days.stream().map(Cadence::weekday).collect(Collectors.joining("、"))
                            + " "
                            + at;
            case MONTH -> "每月 " + dayOfMonth + " 日 " + at;
        };
    }

    static String weekday(DayOfWeek d) {
        return switch (d) {
            case MONDAY -> "一";
            case TUESDAY -> "二";
            case WEDNESDAY -> "三";
            case THURSDAY -> "四";
            case FRIDAY -> "五";
            case SATURDAY -> "六";
            case SUNDAY -> "日";
        };
    }
}
