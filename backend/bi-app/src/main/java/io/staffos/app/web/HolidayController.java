package io.staffos.app.web;

import io.staffos.app.store.HolidayCalendars;
import io.staffos.app.store.HolidayCalendars.HolidayYear;
import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 本租户的节假日安排：所有人可以查看，只有租户管理员可以修改。 */
@RestController
@RequestMapping("/api/v1/holidays")
public class HolidayController {
    private final HolidayCalendars calendars;

    public HolidayController(HolidayCalendars calendars) {
        this.calendars = calendars;
    }

    /**
     * The imported years, latest first.
     *
     * @param canManage whether the caller may change them
     */
    public record HolidayView(boolean canManage, List<HolidayYear> years) {}

    /**
     * One year's calendar as sent.
     *
     * @param days lines such as {@code 2026-10-01~2026-10-07,放假,国庆节}
     */
    public record HolidayDraft(@Nullable String days) {}

    @GetMapping
    public HolidayView listHolidays() {
        Scope scope = CurrentScope.get();
        return new HolidayView(scope.isAdmin(), calendars.years(scope.tenant()));
    }

    @PutMapping("/{year}")
    @Audited("holiday.save")
    public HolidayView saveHolidays(@PathVariable int year, @RequestBody HolidayDraft draft) {
        Scope scope = CurrentScope.get();
        return new HolidayView(
                true, calendars.save(scope, year, Objects.requireNonNullElse(draft.days(), "")));
    }

    @DeleteMapping("/{year}")
    @Audited("holiday.remove")
    public HolidayView removeHolidays(@PathVariable int year) {
        return new HolidayView(true, calendars.remove(CurrentScope.get(), year));
    }
}
