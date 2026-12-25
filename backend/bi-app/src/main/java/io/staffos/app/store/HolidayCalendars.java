package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.time.HolidayCalendar;
import io.staffos.query.time.HolidayText;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 各租户按年导入的节假日安排。安排会改变取数日期，因此只有本租户管理员可以修改。 */
@Component
public class HolidayCalendars {
    /** 其他实例修改后，本实例最多沿用旧安排这么久。 */
    private static final Duration FRESH = Duration.ofSeconds(5);

    private static final int FIRST_YEAR = 2000;
    private static final int LAST_YEAR = 2100;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Map<String, Loaded> loaded = new ConcurrentHashMap<>();

    public HolidayCalendars(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    private record Loaded(HolidayCalendar calendar, long at) {}

    /**
     * One imported year.
     *
     * @param days one line per run of days, as {@link HolidayText} writes them
     */
    public record HolidayYear(int year, String days, String updatedBy, Instant updatedAt) {}

    /** The calendar questions and queries of a tenant use. */
    public HolidayCalendar of(String tenant) {
        long now = System.nanoTime();
        Loaded known = loaded.get(tenant);
        if (known != null && now - known.at() < FRESH.toNanos()) {
            return known.calendar();
        }
        TreeSet<Integer> years = new TreeSet<>();
        List<HolidayCalendar.Day> days = new ArrayList<>();
        for (HolidayYear y : years(tenant)) {
            years.add(y.year());
            days.addAll(HolidayText.parse(y.year(), y.days()));
        }
        HolidayCalendar calendar =
                years.isEmpty() ? HolidayCalendar.NONE : new HolidayCalendar(years, days);
        loaded.put(tenant, new Loaded(calendar, now));
        return calendar;
    }

    /** The imported years of a tenant, latest first. */
    public List<HolidayYear> years(String tenant) {
        return jdbc.sql(
                        "SELECT calendar_year, days, updated_by, updated_at FROM holiday_calendar"
                                + " WHERE tenant_id = ? ORDER BY calendar_year DESC")
                .param(tenant)
                .query((rs, n) ->
                        new HolidayYear(
                                rs.getInt("calendar_year"),
                                rs.getString("days"),
                                rs.getString("updated_by"),
                                rs.getTimestamp("updated_at").toInstant()))
                .list();
    }

    /** Replaces a year's calendar with the given lines. */
    @Transactional
    public List<HolidayYear> save(Scope scope, int year, String text) {
        requireAdmin(scope);
        if (year < FIRST_YEAR || year > LAST_YEAR) {
            throw new BiException(
                    ErrorCode.INVALID_REQUEST, "年份应在 " + FIRST_YEAR + " 至 " + LAST_YEAR);
        }
        String days = HolidayText.format(HolidayText.parse(year, text));
        Timestamp now = Timestamp.from(clock.instant());
        int changed =
                jdbc.sql(
                                "UPDATE holiday_calendar SET days = ?, updated_by = ?, updated_at ="
                                        + " ? WHERE tenant_id = ? AND calendar_year = ?")
                        .params(days, scope.userId(), now, scope.tenant(), year)
                        .update();
        if (changed == 0) {
            jdbc.sql(
                            "INSERT INTO holiday_calendar (tenant_id, calendar_year, days,"
                                    + " updated_by, updated_at) VALUES (?, ?, ?, ?, ?)")
                    .params(scope.tenant(), year, days, scope.userId(), now)
                    .update();
        }
        loaded.remove(scope.tenant());
        return years(scope.tenant());
    }

    public List<HolidayYear> remove(Scope scope, int year) {
        requireAdmin(scope);
        int gone =
                jdbc.sql("DELETE FROM holiday_calendar WHERE tenant_id = ? AND calendar_year = ?")
                        .params(scope.tenant(), year)
                        .update();
        if (gone == 0) {
            throw new BiException(ErrorCode.NOT_FOUND, "没有 " + year + " 年的节假日安排");
        }
        loaded.remove(scope.tenant());
        return years(scope.tenant());
    }

    private static void requireAdmin(Scope scope) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅租户管理员可以修改节假日安排");
        }
    }
}
