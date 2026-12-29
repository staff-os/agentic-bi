package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.time.ResolvedTime;
import io.staffos.query.time.TimeResolver;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TimeResolverTest {
    // 2026-12-15 is a Tuesday. 2026-12-14 23:30 UTC is already 12-15 in Shanghai.
    private final Clock clock =
            Clock.fixed(
                    LocalDate.of(2026, 12, 14).atTime(23, 30).toInstant(ZoneOffset.UTC),
                    ZoneId.of("UTC"));
    private final TimeResolver resolver = new TimeResolver(clock, ZoneId.of("Asia/Shanghai"), 4);

    private ResolvedTime resolve(String relative, Integer n, String... compare) {
        return resolver.resolve(
                new TimeSpec(
                        null, null, TimeRange.relative(relative, n), List.of(compare), null, null));
    }

    @ParameterizedTest
    @CsvSource({
        "today,, 2026-12-15, 2026-12-15",
        "yesterday,, 2026-12-14, 2026-12-14",
        "this_week,, 2026-12-14, 2026-12-15",
        "last_week,, 2026-12-07, 2026-12-13",
        "last_n_days, 7, 2026-12-08, 2026-12-14",
        "last_n_weeks, 2, 2026-11-30, 2026-12-13",
        "this_month,, 2026-12-01, 2026-12-15",
        "last_month,, 2026-11-01, 2026-11-30",
        "last_n_months, 3, 2026-09-01, 2026-11-30",
        "this_quarter,, 2026-10-01, 2026-12-15",
        "last_quarter,, 2026-07-01, 2026-09-30",
        "this_year,, 2026-01-01, 2026-12-15",
        "last_year,, 2025-01-01, 2025-12-31",
        "ytd,, 2026-01-01, 2026-12-15",
    })
    void resolvesRelativeRangesInTheBusinessTimezone(
            String relative, Integer n, LocalDate start, LocalDate end) {
        ResolvedTime t = resolve(relative, n);
        assertThat(t.start()).isEqualTo(start);
        assertThat(t.end()).isEqualTo(end);
    }

    @ParameterizedTest
    @CsvSource({
        "this_year, 2026-04-01, 2026-12-15",
        "last_year, 2025-04-01, 2026-03-31",
        "this_quarter, 2026-10-01, 2026-12-15",
        "last_quarter, 2026-07-01, 2026-09-30",
    })
    void fiscalCalendarStartsTheYearInTheConfiguredMonth(
            String relative, LocalDate start, LocalDate end) {
        ResolvedTime t =
                resolver.resolve(
                        new TimeSpec(
                                null,
                                null,
                                TimeRange.relative(relative, null),
                                List.of(),
                                null,
                                "fiscal"));
        assertThat(t.start()).isEqualTo(start);
        assertThat(t.end()).isEqualTo(end);
        assertThat(t.calendar()).isEqualTo("fiscal");
    }

    @ParameterizedTest
    @CsvSource({
        "last_week, wow, 2026-11-30, 2026-12-06",
        "last_week, yoy, 2025-12-07, 2025-12-13",
        "last_month, mom, 2026-10-01, 2026-10-31",
        "yesterday, dod, 2026-12-13, 2026-12-13",
    })
    void shiftsComparisonPeriods(String relative, String compare, LocalDate start, LocalDate end) {
        ResolvedTime t = resolve(relative, null, compare);
        assertThat(t.compare().get(compare).start()).isEqualTo(start);
        assertThat(t.compare().get(compare).end()).isEqualTo(end);
    }

    /** 上一个等长周期与本期首尾相接。按月的范围按自然月数，其他按天数。 */
    @ParameterizedTest
    @CsvSource({
        "last_n_days, 30, 2026-10-16, 2026-11-14",
        "last_n_days, 7, 2026-12-01, 2026-12-07",
        "last_n_weeks, 2, 2026-11-16, 2026-11-29",
        "last_n_months, 3, 2026-06-01, 2026-08-31",
        "last_month,, 2026-10-01, 2026-10-31",
        "last_quarter,, 2026-04-01, 2026-06-30",
        "last_week,, 2026-11-30, 2026-12-06",
        "this_month,, 2026-11-16, 2026-11-30",
        "yesterday,, 2026-12-13, 2026-12-13",
    })
    void thePreviousPeriodIsAsLongAndEndsTheDayBefore(
            String relative, Integer n, LocalDate start, LocalDate end) {
        ResolvedTime t = resolve(relative, n, "pop");
        assertThat(t.compare().get("pop")).isEqualTo(new ResolvedTime.Period(start, end));
        assertThat(end.plusDays(1)).isEqualTo(t.start());
    }

    /** 近 30 天、近 4 周恰好是整月时，仍按天数往前推。 */
    @ParameterizedTest
    @CsvSource({
        "2026-12-01, last_n_days, 30, 2026-10-02, 2026-10-31",
        "2027-03-01, last_n_weeks, 4, 2027-01-04, 2027-01-31",
    })
    void rollingDaysStayDaysEvenWhenTheyFillAMonth(
            LocalDate today, String relative, int n, LocalDate start, LocalDate end) {
        var at =
                new TimeResolver(
                        Clock.fixed(today.atTime(12, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC),
                        ZoneOffset.UTC,
                        1);
        var t =
                at.resolve(
                        new TimeSpec(
                                null,
                                null,
                                TimeRange.relative(relative, n),
                                List.of("pop"),
                                null,
                                null));
        assertThat(t.compare().get("pop")).isEqualTo(new ResolvedTime.Period(start, end));
    }

    @ParameterizedTest
    @CsvSource({
        "2026-11-30, mom, 2026-10-30",
        "2025-02-28, yoy, 2024-02-28",
        "2024-02-29, yoy, 2023-02-28",
        "2026-03-31, mom, 2026-02-28",
        "2024-03-31, mom, 2024-02-29",
        "2026-03-15, mom, 2026-02-15"
    })
    void singleDaysStaySingleDays(LocalDate day, String compare, LocalDate expected) {
        var p = TimeResolver.shift(new ResolvedTime.Period(day, day), compare);
        assertThat(p).isEqualTo(new ResolvedTime.Period(expected, expected));
    }

    @ParameterizedTest
    @CsvSource({
        "2026-03-01, 2026-03-31, mom, 2026-02-01, 2026-02-28",
        "2025-02-01, 2025-02-28, yoy, 2024-02-01, 2024-02-29"
    })
    void wholeMonthsShiftToWholeMonths(
            LocalDate s, LocalDate e, String compare, LocalDate ps, LocalDate pe) {
        var p = TimeResolver.shift(new ResolvedTime.Period(s, e), compare);
        assertThat(p.start()).isEqualTo(ps);
        assertThat(p.end()).isEqualTo(pe);
    }
}
