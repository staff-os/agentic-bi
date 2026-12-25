package io.staffos.freshness;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * How often a scheduled metadata sync runs.
 *
 * @param unit every few hours, every day or every week
 * @param everyHours hours between runs of an hourly schedule; divides a day, so runs fall on the
 *     same times every day
 * @param weekday day of a weekly schedule
 */
public record SyncFrequency(Unit unit, int everyHours, DayOfWeek weekday) {
    private static final Set<Integer> HOURS = Set.of(1, 2, 3, 4, 6, 8, 12);

    /** The repeating unit. */
    public enum Unit {
        HOURLY,
        DAILY,
        WEEKLY
    }

    public static final SyncFrequency DAILY = new SyncFrequency(Unit.DAILY, 6, DayOfWeek.MONDAY);

    /** A frequency as sent; missing parts take their defaults. */
    public static SyncFrequency of(
            @Nullable Unit unit, @Nullable Integer everyHours, @Nullable Integer weekday) {
        int hours = everyHours == null ? DAILY.everyHours() : everyHours;
        if (!HOURS.contains(hours)) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "同步间隔可选 1、2、3、4、6、8、12 小时");
        }
        int day = weekday == null ? 1 : weekday;
        if (day < 1 || day > 7) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "星期应为 1（周一）到 7（周日）");
        }
        return new SyncFrequency(unit == null ? Unit.DAILY : unit, hours, DayOfWeek.of(day));
    }

    /** The first run strictly after {@code from}; {@code at} also anchors the hourly runs. */
    Instant next(Instant from, LocalTime at, ZoneId zone) {
        LocalDate day = from.atZone(zone).toLocalDate();
        while (true) {
            if (unit != Unit.WEEKLY || day.getDayOfWeek() == weekday) {
                int step = unit == Unit.HOURLY ? everyHours : 24;
                for (int hour = at.getHour() % step; hour < 24; hour += step) {
                    ZonedDateTime run = day.atTime(hour, at.getMinute()).atZone(zone);
                    if (run.toInstant().isAfter(from)) {
                        return run.toInstant();
                    }
                }
            }
            day = day.plusDays(1);
        }
    }
}
