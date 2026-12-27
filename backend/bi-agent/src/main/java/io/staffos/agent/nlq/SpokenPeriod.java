package io.staffos.agent.nlq;

import java.time.temporal.ChronoUnit;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 显式起止日与用户复述的天数必须相符，端点都计入区间。 */
record SpokenPeriod(String remaining, @Nullable Dates dates) {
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
            return null;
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
}
