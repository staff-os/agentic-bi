package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 显式起止日与用户复述的天数必须相符，端点都计入区间。 */
record SpokenPeriod(String remaining, @Nullable Dates dates) {
    private static final Vocabulary LEXICON = Vocabulary.of("spoken");

    private static final String N = "(?:[0-9]{1,2}|[一二三四五六七八九]?十[一二三四五六七八九]?|[一二两三四五六七八九])";
    private static final Pattern INTERVAL =
            Pattern.compile(
                    "(?:在|从|自)?((?:(?:20[0-9]{2}|今|去)年)?"
                            + N
                            + "月"
                            + N
                            + "[日号](?:到|至|~|～)(?:(?:20[0-9]{2}年)?"
                            + N
                            + "月)?("
                            + N
                            + ")[日号])(?:(?:这|共计?|合计|一共)?("
                            + N
                            + ")天|这段时间|期间)?");
    private static final Pattern MONTH_TO_DATE =
            Pattern.compile("(?:从|自)?(?:本月|这个月)(?:的?第一天|一日|1日|月初|初)(?:到|至)(?:昨天|昨日)");
    private static final Pattern SINGLE =
            Pattern.compile(
                    "(?<![0-9年一二三四五六七八九十])(?:在)?((?:(?:20[0-9]{2}|今|去)年)?"
                            + N
                            + "月(?:份)?"
                            + N
                            + "[日号])(?:当天|当日)?");

    static @Nullable Dates relative(java.util.regex.Matcher time, LocalDate now) {
        String phrase = time.group();
        LocalDate monday =
                now.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1);
        if (phrase.startsWith("上周末")) {
            return new Dates(monday.plusDays(5), monday.plusDays(6));
        }
        if ("上上周".equals(phrase)) {
            monday = monday.minusWeeks(1);
        }
        if (phrase.endsWith("周")) {
            return new Dates(monday, monday.plusDays(6));
        }
        if ("昨天".equals(phrase) || "昨日".equals(phrase)) {
            return new Dates(now.minusDays(1), now.minusDays(1));
        }
        YearMonth month = YearMonth.from(now).minusMonths(1);
        if (time.group(1) != null) {
            int m = TimePhrases.number(time.group(1));
            if (m < 1 || m > 12) {
                return null;
            }
            month = YearMonth.of(now.getYear(), m);
            if (month.isAfter(YearMonth.from(now))) {
                return null;
            }
        }
        int last =
                time.group(3) == null ? month.lengthOfMonth() : TimePhrases.number(time.group(3));
        if (last < 1 || last > month.lengthOfMonth()) {
            return null;
        }
        if ("最后".equals(time.group(2)) || "末尾".equals(time.group(2))) {
            return new Dates(month.atEndOfMonth().minusDays(last - 1L), month.atEndOfMonth());
        }
        return new Dates(month.atDay(1), month.atDay(last));
    }

    private static final Pattern NAMED_MONTH =
            Pattern.compile("(?<![0-9])(?:20[0-9]{2}|去|今)年" + N + "月份?(?![0-9一二三四五六七八九十])");

    private static final Pattern CURRENT =
            Pattern.compile(
                    LEXICON.expand(
                                    "^(?:(?:请问|请|查询|统计|帮我)[，,]?)?({{period.current}}|上个?季度|(?:最近|近|过去)")
                            + EditPeriod.NUMBER
                            + LEXICON.expand("(?:天|周|个?月))(?!末|的?第|{{period.boundary}}|[到至])"));

    /** 相对期间只在句首读取，起止日交给同一查询时钟，避免人工重建自然周、季度或滚动窗口。 */
    static @Nullable SpokenPeriod window(
            String text, Day day, io.staffos.query.QueryService queries) {
        var explicit = interval(text, day);
        if (explicit != null) {
            return explicit;
        }
        var named = NAMED_MONTH.matcher(text);
        if (named.find()) {
            var found = CalendarPhrases.find(named.group(), day);
            if (found.size() != 1
                    || !found.getFirst().text().equals(named.group())
                    || found.getFirst().dates() == null) {
                return new SpokenPeriod(text, null);
            }
            return new SpokenPeriod(named.replaceFirst(""), found.getFirst().dates());
        }
        var m = CURRENT.matcher(text);
        if (!m.find()) {
            return null;
        }
        var range = EditPeriod.read(m.group(1), day);
        if (range == null) {
            return new SpokenPeriod(text, null);
        }
        var period = queries.period(range);
        return new SpokenPeriod(m.replaceFirst(""), new Dates(period.start(), period.end()));
    }

    static boolean explicit(String text) {
        return SINGLE.matcher(text).find()
                || INTERVAL.matcher(text).find()
                || NAMED_MONTH.matcher(text).find()
                || CURRENT.matcher(text).find();
    }

    static @Nullable SpokenPeriod interval(String text, Day day) {
        var month = MONTH_TO_DATE.matcher(text);
        if (month.find()) {
            var today = day.date();
            return new SpokenPeriod(
                    month.replaceFirst(""),
                    today.getDayOfMonth() == 1
                            ? null
                            : new Dates(today.withDayOfMonth(1), today.minusDays(1)));
        }
        var match = INTERVAL.matcher(text);
        if (!match.find()) {
            return single(text, day);
        }
        String expression = match.group(1);
        var found = CalendarPhrases.find(expression, day);
        var dates =
                found.size() == 1 && found.getFirst().text().equals(expression)
                        ? found.getFirst().dates()
                        : null;
        // 日历解析会把尚未结束的日期截到今天。不能把截断后的天数当作用户给出的完整期间。
        if (dates == null
                || dates.end().getDayOfMonth() != TimePhrases.number(match.group(2))
                || match.group(3) != null
                        && ChronoUnit.DAYS.between(dates.start(), dates.end()) + 1
                                != TimePhrases.number(match.group(3))) {
            return new SpokenPeriod(text, null);
        }
        return new SpokenPeriod(match.replaceFirst(""), dates);
    }

    /** 先匹配完整单日，再交给月份语法。只取原句中的日期片段，不吞掉紧邻的取值和时间角色。 */
    private static @Nullable SpokenPeriod single(String text, Day day) {
        var match = SINGLE.matcher(text);
        if (!match.find()) {
            return null;
        }
        var expression = match.group(1);
        var found = CalendarPhrases.find(expression, day);
        if (found.size() != 1 || !found.getFirst().text().equals(expression)) {
            return new SpokenPeriod(text, null);
        }
        var dates = found.getFirst().dates();
        if (dates == null || !dates.start().equals(dates.end())) {
            return new SpokenPeriod(text, null);
        }
        String remaining = match.replaceFirst("");
        if (remaining.matches(LEXICON.expand(".*(?:{{period.relative}}).*"))
                || SINGLE.matcher(remaining).find()) {
            return new SpokenPeriod(text, null);
        }
        return new SpokenPeriod(remaining, dates);
    }
}
