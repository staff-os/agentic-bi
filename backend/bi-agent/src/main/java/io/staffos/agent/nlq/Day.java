package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.query.time.HolidayCalendar;
import io.staffos.query.time.Today;
import java.time.LocalDate;

/**
 * The day a question is asked on.
 *
 * @param date the day relative and calendar periods are counted from
 * @param holidays the holidays the asker's tenant has imported
 */
public record Day(LocalDate date, HolidayCalendar holidays) {
    public static Day of(Today today, Scope scope) {
        return new Day(today.today(), today.holidays(scope.tenant()));
    }

    /** A day without any holiday calendar. */
    static Day plain(LocalDate date) {
        return new Day(date, HolidayCalendar.NONE);
    }
}
