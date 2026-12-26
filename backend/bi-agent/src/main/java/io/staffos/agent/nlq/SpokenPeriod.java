package io.staffos.agent.nlq;

import java.time.temporal.ChronoUnit;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 显式起止日与用户复述的天数必须相符，端点都计入区间。 */
record SpokenPeriod(String remaining, @Nullable Dates dates) {
    private static final String N = "(?:[0-9]{1,2}|[一二三四五六七八九]?十[一二三四五六七八九]?|[一二两三四五六七八九])";
    private static final Pattern INTERVAL =
            Pattern.compile(
                    "(?:从|自)?((?:20[0-9]{2}年)?"
                            + N
                            + "月"
                            + N
                            + "[日号](?:到|至|~|～)(?:(?:20[0-9]{2}年)?"
                            + N
                            + "月)?("
                            + N
                            + ")[日号])(?:这|共计?|合计|一共)?("
                            + N
                            + ")天");

    static @Nullable SpokenPeriod interval(String text, Day day) {
        if (!text.contains("天")) {
            return null;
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
                || ChronoUnit.DAYS.between(dates.start(), dates.end()) + 1
                        != TimePhrases.number(match.group(3))) {
            return new SpokenPeriod(text, null);
        }
        return new SpokenPeriod(match.replaceFirst(""), dates);
    }
}
