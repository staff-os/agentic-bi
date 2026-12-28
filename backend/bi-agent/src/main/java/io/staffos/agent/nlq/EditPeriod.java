package io.staffos.agent.nlq;

import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 追问必须完整消费一个日期范围，与首问共用单日、区间和中文日期的校验。 */
public final class EditPeriod {
    private static final Map<String, String> RELATIVE =
            Map.ofEntries(
                    Map.entry("今天", "today"),
                    Map.entry("今日", "today"),
                    Map.entry("昨天", "yesterday"),
                    Map.entry("昨日", "yesterday"),
                    Map.entry("本周", "this_week"),
                    Map.entry("这周", "this_week"),
                    Map.entry("上周", "last_week"),
                    Map.entry("上星期", "last_week"),
                    Map.entry("本月", "this_month"),
                    Map.entry("这个月", "this_month"),
                    Map.entry("上月", "last_month"),
                    Map.entry("上个月", "last_month"),
                    Map.entry("上一个月", "last_month"));
    public static final String NUMBER =
            "(?:[1-9][0-9]{0,2}|[一二三四五六七八九]?十[一二三四五六七八九]?|[一二两三四五六七八九])";
    private static final Pattern MONTH = Pattern.compile("^(?:(20[0-9]{2})年)?(" + NUMBER + ")月份?$");
    private static final Pattern PART =
            Pattern.compile("^(.{1,12}?月(?:份)?)(?:的)?(头|前|最后|末尾)(" + NUMBER + ")天$");
    private static final Pattern MOVING = Pattern.compile("^(?:最近|近|过去)(" + NUMBER + ")(天|周|个?月)$");
    private static final Pattern PREFIX =
            Pattern.compile(
                    "^(?:(?:只)?(?:把|将)?(?:时间范围|统计日期|统计时间|查询时间|时间段|日期|时间)(?:往前|向前)?)?(?:改为|改到|改成|改看|调至|换到|换为|换成|换|切到|切换到|调整为|调整到|用|那)");
    private static final Pattern EXACT =
            Pattern.compile(
                    "^(?:从|自|在)?(?:20[0-9]{2}年|去年|今年)?"
                            + NUMBER
                            + "月"
                            + NUMBER
                            + "[日号](?:(?:到|至|~|～)(?:(?:20[0-9]{2}年)?"
                            + NUMBER
                            + "月)?"
                            + NUMBER
                            + "[日号])?(?:当天|当日)?$");

    private EditPeriod() {}

    public static int number(String token) {
        return TimePhrases.number(token);
    }

    /** 完整查询也按首问的周期规则重绑环比。无法确定上一期时不可悄悄丢掉对比。 */
    public static @Nullable List<String> comparisons(TimeRange range, List<String> old, Day day) {
        if (old.isEmpty() || old.equals(List.of("yoy"))) {
            return old;
        }
        if (old.size() != 1) {
            return null;
        }
        String previous =
                TimePhrases.previous(
                        new TimePhrases.Range(range.relative(), range.n(), Dates.of(range), ""),
                        day);
        return previous == null ? null : List.of(previous);
    }

    public static boolean command(String text) {
        String period = PREFIX.matcher(text).replaceFirst("");
        return MONTH.matcher(period).matches()
                || PART.matcher(period).matches()
                || EXACT.matcher(period).matches()
                || MOVING.matcher(period).matches()
                || RELATIVE.containsKey(period)
                || period.matches("(?:上周末|上上周|本月第一天到昨天)");
    }

    public static @Nullable TimeRange read(String text, Day day) {
        String term = PREFIX.matcher(text).replaceFirst("");
        String period = RELATIVE.get(term);
        if (period != null) {
            return TimeRange.relative(period, null);
        }
        var rolling = MOVING.matcher(term);
        if (rolling.matches()) {
            String unit =
                    switch (rolling.group(2)) {
                        case "天" -> "last_n_days";
                        case "周" -> "last_n_weeks";
                        default -> "last_n_months";
                    };
            return TimeRange.relative(unit, number(rolling.group(1)));
        }
        var explicit = SpokenPeriod.interval(term, day);
        if (explicit != null) {
            var span = explicit.dates();
            return explicit.remaining().isEmpty() && span != null ? span.range() : null;
        }
        if (term.matches("上周末|上上周")) {
            var dates = CalendarPhrases.find(term, day);
            if (dates.size() == 1 && dates.getFirst().text().equals(term)) {
                var interval = dates.getFirst().dates();
                return interval == null ? null : interval.range();
            }
            return null;
        }
        var part = PART.matcher(term);
        if (!part.matches()) {
            return month(term, day.date());
        }
        var month = month(part.group(1), day.date());
        int n = number(part.group(3));
        if (month == null) {
            return null;
        }
        var first = month.start();
        var last = month.end();
        if (first == null || last == null || n > first.lengthOfMonth()) {
            return null;
        }
        return switch (part.group(2)) {
            case "前", "头" -> TimeRange.absolute(first, first.plusDays(n - 1L));
            default -> TimeRange.absolute(last.minusDays(n - 1L), last);
        };
    }

    private static @Nullable TimeRange month(String text, LocalDate today) {
        YearMonth current = YearMonth.from(today);
        var m = MONTH.matcher(text);
        YearMonth selected;
        if (m.matches()) {
            int month = number(m.group(2));
            if (month > 12) {
                return null;
            }
            selected =
                    YearMonth.of(
                            m.group(1) == null ? today.getYear() : Integer.parseInt(m.group(1)),
                            month);
        } else if ("last_month".equals(RELATIVE.get(text))) {
            selected = current.minusMonths(1);
        } else if ("this_month".equals(RELATIVE.get(text))) {
            selected = current;
        } else {
            return null;
        }
        return selected.isAfter(current)
                ? null
                : TimeRange.absolute(selected.atDay(1), selected.atEndOfMonth());
    }
}
