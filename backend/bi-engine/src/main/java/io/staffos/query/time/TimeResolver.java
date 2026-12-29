package io.staffos.query.time;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.time.ResolvedTime.Period;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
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
    private final Function<String, HolidayCalendar> holidays;

    public TimeResolver(Clock clock, ZoneId defaultZone, int fiscalStartMonth) {
        this(clock, defaultZone, fiscalStartMonth, tenant -> HolidayCalendar.NONE);
    }

    /**
     * @param holidays the holiday calendar of a tenant
     */
    public TimeResolver(
            Clock clock,
            ZoneId defaultZone,
            int fiscalStartMonth,
            Function<String, HolidayCalendar> holidays) {
        this.holidays = holidays;
        if (fiscalStartMonth < 1 || fiscalStartMonth > 12) {
            throw new IllegalArgumentException("fiscalStartMonth must be 1..12");
        }
        this.clock = clock;
        this.defaultZone = defaultZone;
        this.fiscalStartMonth = fiscalStartMonth;
    }

    /** The holidays a tenant has imported. */
    public HolidayCalendar holidays(String tenant) {
        return holidays.apply(tenant);
    }

    /** Resolves a time spec that counts every day of its range. */
    public ResolvedTime resolve(TimeSpec spec) {
        return resolve(spec, HolidayCalendar.NONE);
    }

    /** Resolves the range, the comparison periods and the days counted, by a tenant's calendar. */
    public ResolvedTime resolve(TimeSpec spec, String tenant) {
        return resolve(spec, spec.days() == null ? HolidayCalendar.NONE : holidays(tenant));
    }

    private ResolvedTime resolve(TimeSpec spec, HolidayCalendar known) {
        ZoneId zone = spec.timezone() == null ? defaultZone : ZoneId.of(spec.timezone());
        String calendar = spec.calendar() == null ? "natural" : spec.calendar();
        LocalDate today = LocalDate.now(clock.withZone(zone));
        if (spec.allRecords()
                && (spec.grain() != null || spec.days() != null || !spec.compare().isEmpty())) {
            throw new io.staffos.common.BiException(
                    io.staffos.common.ErrorCode.INVALID_QUERY, "全部历史不能与分期、日历筛选或同期比较同时使用");
        }
        Period p = range(spec.range(), today, "fiscal".equals(calendar));
        Map<String, Period> compare = new LinkedHashMap<>();
        TimeRange asked = spec.range();
        TimeSpec.Span lastYear = asked == null ? null : asked.lastYear();
        for (String c : spec.compare()) {
            boolean days = TimeSpec.POP.equals(c) && countsDays(spec.range());
            Period before =
                    "yoy".equals(c) && lastYear != null
                            ? new Period(lastYear.start(), lastYear.end())
                            : days ? daysBefore(p) : shift(p, c);
            compare.put(c, new Period(before.start(), before.end(), only(spec, before, known)));
        }
        return new ResolvedTime(
                p.start(), p.end(), compare, zone.getId(), calendar, only(spec, p, known));
    }

    private static ResolvedTime.@Nullable Days only(
            TimeSpec spec, Period p, HolidayCalendar known) {
        String kind = spec.days();
        if (kind == null) {
            return null;
        }
        Integer missing = known.missing(p);
        if (missing != null) {
            throw new BiException(
                    ErrorCode.INVALID_QUERY,
                    "还没有导入 " + missing + " 年的节假日安排，不能区分工作日和节假日",
                    Map.of("year", missing));
        }
        return new ResolvedTime.Days(kind, known.days(kind, p));
    }

    /** Today's date in the default zone. */
    public LocalDate today() {
        return today(null);
    }

    public LocalDate today(@Nullable String timezone) {
        return LocalDate.now(clock.withZone(timezone == null ? defaultZone : ZoneId.of(timezone)));
    }

    private Period range(@Nullable TimeRange r, LocalDate today, boolean fiscal) {
        if (r == null) {
            throw new BiException(ErrorCode.INVALID_QUERY, "请先确定统计时间范围");
        }
        String relative = r.relative();
        if (relative == null) {
            return new Period(
                    java.util.Objects.requireNonNull(r.start()),
                    java.util.Objects.requireNonNull(r.end()));
        }
        Integer count = r.n();
        int n = count == null ? 1 : count;
        LocalDate weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate monthStart = today.withDayOfMonth(1);
        LocalDate quarterStart = quarterStart(today, fiscal);
        LocalDate yearStart = yearStart(today, fiscal);
        return switch (relative) {
            // 仅为不分段查询的内部构造范围，编译时不生成日期谓词或日期血缘。
            case "all_records" -> new Period(LocalDate.of(1, 1, 1), LocalDate.of(9999, 12, 31));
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
            case "last_quarter" ->
                    new Period(quarterStart.minusMonths(3), quarterStart.minusDays(1));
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
        long months = ChronoUnit.MONTHS.between(ys, d.withDayOfMonth(1));
        return ys.plusMonths(months - months % 3);
    }

    /** 近 N 天 and 近 N 周 stay a number of days, even when they happen to fill a calendar month. */
    private static boolean countsDays(@Nullable TimeRange r) {
        return r == null
                || "last_n_days".equals(r.relative())
                || "last_n_weeks".equals(r.relative());
    }

    private static Period daysBefore(Period p) {
        LocalDate end = p.start().minusDays(1);
        return new Period(end.minusDays(ChronoUnit.DAYS.between(p.start(), p.end())), end);
    }

    /** The period just before: as many calendar months for whole months, as many days otherwise. */
    private static Period before(Period p) {
        LocalDate next = p.end().plusDays(1);
        if (p.start().getDayOfMonth() != 1 || next.getDayOfMonth() != 1) {
            return daysBefore(p);
        }
        long months = ChronoUnit.MONTHS.between(p.start(), next);
        return new Period(p.start().minusMonths(months), p.start().minusDays(1));
    }

    /**
     * The comparison period: the same span one day, week, month or year earlier, or the period just
     * before.
     */
    public static Period shift(Period p, String compare) {
        return switch (compare) {
            case "dod" -> new Period(p.start().minusDays(1), p.end().minusDays(1));
            case "wow" -> new Period(p.start().minusWeeks(1), p.end().minusWeeks(1));
            case "mom" -> shiftMonths(p, 1);
            case "yoy" -> shiftMonths(p, 12);
            case TimeSpec.POP -> before(p);
            default -> throw new IllegalArgumentException("Unknown compare " + compare);
        };
    }

    private static Period shiftMonths(Period p, int months) {
        LocalDate start = p.start().minusMonths(months);
        if (p.start().equals(p.end())) {
            return new Period(start, start);
        }
        LocalDate end = p.end().minusMonths(months);
        if (p.end().getDayOfMonth() == p.end().lengthOfMonth()) {
            end = end.with(TemporalAdjusters.lastDayOfMonth());
        }
        return new Period(start, end);
    }
}
