package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.QueryResult;
import io.staffos.query.time.HolidayCalendar;
import io.staffos.query.time.HolidayText;
import io.staffos.query.time.ResolvedTime.Period;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 节假日安排的导入、判断与按工作日取数。演示时钟的今天是 2026-12-15。 */
class HolidayCalendarTest {
    private static final QueryFixture F = QueryFixture.shared();
    private static final HolidayCalendar DAYS = QueryFixture.holidays();

    @ParameterizedTest
    @CsvSource({
        "国庆节, 2026, 2026-10-01, 2026-10-07",
        "国庆节, 2025, 2025-10-01, 2025-10-08",
        "中秋节, 2025, 2025-10-01, 2025-10-08",
        "春节, 2026, 2026-02-15, 2026-02-23",
        "春节, 2025, 2025-01-28, 2025-02-04",
    })
    void aHolidayIsItsRunOfDaysOff(String name, int year, LocalDate start, LocalDate end) {
        assertThat(DAYS.holiday(name, year)).isEqualTo(new Period(start, end));
    }

    @Test
    void makeUpDaysAreWorkedAndHolidaysOnWeekdaysAreNot() {
        var october = new Period(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 11));
        assertThat(DAYS.days("workday", october))
                .containsExactly(
                        LocalDate.of(2026, 10, 8),
                        LocalDate.of(2026, 10, 9),
                        LocalDate.of(2026, 10, 10));
        assertThat(DAYS.days("offday", october)).hasSize(8).contains(LocalDate.of(2026, 10, 11));
        assertThat(DAYS.days("holiday", october)).hasSize(7);
        assertThat(DAYS.holiday("国庆节", 2027)).isNull();
    }

    @Test
    void writesBackWhatItRead() {
        String text = "2026-10-01~2026-10-07,放假,国庆节\n2026-10-10,上班,国庆节";
        assertThat(HolidayText.format(HolidayText.parse(2026, text))).isEqualTo(text);
        assertThat(HolidayText.parse(2026, "2026-05-01，休，五一"))
                .singleElement()
                .satisfies(d -> assertThat(d.name()).isEqualTo("劳动节"));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "2026-10-1,放假,国庆节 | 第 1 行",
                "2025-10-01,放假,国庆节 | 不在 2026 年",
                "2026-10-01,放,国庆节 | “放假”或“上班”",
                "2026-10-01,放假,双十一 | 不认识节日",
                "2026-10-08,上班,国庆节 | 不是周末",
                "2026-10-01~2026-10-31,放假,国庆节 | 不超过 15 天",
                "2026-10-07~2026-10-01,放假,国庆节 | 起止日期",
                "2026-10-01,国庆节 | 三项",
                "# 只有说明 | 没有内容",
            })
    void explainsWhatIsWrongWithALine(String text, String reason) {
        assertThatThrownBy(() -> HolidayText.parse(2026, text)).hasMessageContaining(reason);
    }

    @Test
    void refusesRepeatedDaysAndHolidaysWithGaps() {
        assertThatThrownBy(() -> HolidayText.parse(2026, "2026-10-01,放假,国庆节\n2026-10-01,放假,中秋节"))
                .hasMessageContaining("第 2 行")
                .hasMessageContaining("重复");
        assertThatThrownBy(() -> HolidayText.parse(2026, "2026-10-01,放假,国庆节\n2026-10-03,放假,国庆节"))
                .hasMessageContaining("不连续");
    }

    @Test
    void workdaysAndDaysOffAddUpToTheWholeMonth() {
        double all = gmv("'range':{'relative':'last_month'}");
        double worked = gmv("'range':{'relative':'last_month'},'days':'workday'");
        double off = gmv("'range':{'relative':'last_month'},'days':'offday'");
        assertThat(worked).isPositive();
        assertThat(off).isPositive();
        assertThat(worked + off).isCloseTo(all, org.assertj.core.data.Offset.offset(0.01));
        // 2026 年 11 月没有法定假日。
        assertThat(run("'range':{'relative':'last_month'},'days':'holiday'").rows().getFirst())
                .containsEntry("gmv", null);
    }

    @Test
    void aDailyAverageDividesByTheDaysCounted() {
        QueryResult r =
                F.service.execute(
                        Q.of(
                                "{'metrics':['gmv'],'derived':[{'name':'d','expr':'daily(gmv)'}],"
                                    + "'time':{'range':{'relative':'last_month'},'days':'workday'}}"),
                        DemoModel.admin("a"));
        var row = r.rows().getFirst();
        double gmv = ((Number) row.get("gmv")).doubleValue();
        assertThat(((Number) row.get("d")).doubleValue())
                .isCloseTo(gmv / 21, org.assertj.core.data.Offset.offset(0.01));
    }

    @Test
    void comparesAHolidayWithTheSameHolidayAndSaysWhenItsLengthDiffers() {
        var c =
                F.service.compile(
                        Q.of(
                                "{'metrics':['gmv'],'time':{'compare':['yoy'],'range':{'start':'2026-10-01',"
                                    + "'end':'2026-10-07','last_year':{'start':'2025-10-01','end':'2025-10-08'}}}}"),
                        DemoModel.admin("a"));
        assertThat(c.resolvedTime().compare().get("yoy"))
                .isEqualTo(new Period(LocalDate.of(2025, 10, 1), LocalDate.of(2025, 10, 8)));
        assertThat(c.warnings()).anyMatch(w -> w.contains("本期 7 天，对比期 8 天"));
    }

    @Test
    void saysWhichYearHasNoCalendar() {
        assertThatThrownBy(() ->
                        run("'range':{'start':'2024-12-01','end':'2024-12-31'},'days':'workday'"))
                .hasMessageContaining("还没有导入 2024 年");
        assertThat(new HolidayCalendar(Set.of(), List.of()).has(2026)).isFalse();
    }

    @Test
    void streaksNeedWholePeriods() {
        assertThatThrownBy(() ->
                        F.service.compile(
                                Q.of(
                                        "{'metrics':['gmv'],'derived':[{'name':'f','expr':'falls(gmv,"
                                            + " 1)'}],'time':{'grain':'month','days':'workday',"
                                            + "'range':{'relative':'last_n_months','n':2}}}"),
                                DemoModel.admin("a")))
                .hasMessageContaining("不能只看工作日");
    }

    private static double gmv(String time) {
        return ((Number) run(time).rows().getFirst().get("gmv")).doubleValue();
    }

    private static QueryResult run(String time) {
        SemanticQuery q = Q.of("{'metrics':['gmv'],'time':{" + time + "}}");
        return F.service.execute(q, DemoModel.admin("a"));
    }
}
