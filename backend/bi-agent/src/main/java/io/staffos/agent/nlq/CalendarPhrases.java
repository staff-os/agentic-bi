package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Calendar periods in a question: 11月, 12月1日到7日, 上上周, 上周末, 双十一. Without a year the latest one that
 * has begun is meant; a period still running ends today.
 */
final class CalendarPhrases {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    /**
     * One period.
     *
     * @param at where the words start
     * @param text the words
     * @param dates the days; null when they cannot be told, e.g. 国庆 or 前几天
     */
    record Found(int at, String text, @Nullable Dates dates) {}

    /** Turns matched words into days, given the period a range started with. */
    private interface Reading {
        @Nullable Dates dates(Matcher m, LocalDate today, @Nullable Dates first);
    }

    private static final String NUMBER = "(?:[0-9]{1,2}|[一二三四五六七八九]?十[一二三四五六七八九]?|[一二三四五六七八九])";
    private static final String COUNT = "[0-9一二两三四五六七八九十]";
    private static final String YEAR = "(?:(?:(?:20)?[0-9]{2}|去|今|本|前)年)";
    private static final String TO = "\\s*[到至~～—–－-]\\s*";
    private static final String MONTH_REF = "(?:上上?个?月|本月|这个?月|当月)";
    private static final String HOLIDAY = "国庆节?|春节|五一|中秋节?|端午节?|清明节?|元旦|双十一|双11|双十二|双12|618|十一";

    private static final Pattern RANGE_WORD = Pattern.compile(TO);
    private static final Pattern NOW = Pattern.compile("(昨[天日])|今[天日]|今(?!年)|现在|目前");
    private static final Pattern SINCE =
            Pattern.compile(LEXICON.expand("(?:{{calendar.limit}}|后(?!") + COUNT + "|半))");

    /** Words that narrow the period in a way that cannot be told, so it must not be used whole. */
    private static final Pattern VAGUE =
            Pattern.compile(
                    "(?:之前|以前|前后|左右|前(?!"
                            + COUNT
                            + ")|[初底末]|[上下]半月|的?第"
                            + NUMBER
                            + "个?(?:周|星期)|的?(?:工作日|节假日))");

    private static final Map<Pattern, Reading> READINGS = readings();

    /** 12.7 alone may be any number, so it is only a date where a range ends. */
    private static final Map<Pattern, Reading> RANGE_ENDS = new LinkedHashMap<>(READINGS);

    static {
        RANGE_ENDS.put(
                Pattern.compile("([0-9]{1,2})[./]([0-9]{1,2})(?![0-9%万亿])"),
                (m, today, first) -> dayOf(null, number(m, 1), number(m, 2), today, first));
    }

    private CalendarPhrases() {}

    /** Every calendar period in the text, from left to right. */
    static List<Found> find(String q, Day today) {
        List<Found> out = new ArrayList<>();
        for (int i = 0; i < q.length(); ) {
            Found holiday = HolidayPhrases.at(q, i, today);
            Found f = holiday == null ? at(q, i, today.date()) : holiday;
            if (f == null) {
                i++;
            } else {
                out.add(f);
                i += f.text().length();
            }
        }
        return out;
    }

    private static @Nullable Found at(String q, int from, LocalDate today) {
        Point a = point(q, from, today, null);
        if (a == null) {
            return null;
        }
        int end = a.end();
        Dates dates = a.dates();
        Matcher to = looking(RANGE_WORD, q, end);
        if (to != null) {
            Matcher now = looking(NOW, q, to.end());
            Point b = now == null ? point(q, to.end(), today, dates) : null;
            if (now != null) {
                end = now.end();
                dates = until(dates, now.group(1) == null ? today : today.minusDays(1));
            } else if (b != null) {
                end = b.end();
                Dates last = b.dates();
                dates = last == null ? null : until(dates, last.end());
            }
        }
        Matcher since = looking(SINCE, q, end);
        Matcher vague = looking(VAGUE, q, end);
        if (since != null) {
            end = since.end();
            dates = until(dates, today);
        } else if (vague != null) {
            end = vague.end();
            dates = null;
        }
        return new Found(from, q.substring(from, end), dates);
    }

    private static @Nullable Dates until(@Nullable Dates first, LocalDate end) {
        return first == null || end.isBefore(first.start()) ? null : new Dates(first.start(), end);
    }

    private record Point(int end, @Nullable Dates dates) {}

    private static @Nullable Point point(
            String q, int from, LocalDate today, @Nullable Dates first) {
        for (Map.Entry<Pattern, Reading> e : (first == null ? READINGS : RANGE_ENDS).entrySet()) {
            Matcher m = looking(e.getKey(), q, from);
            if (m != null) {
                Dates d;
                try {
                    d = e.getValue().dates(m, today, first);
                } catch (DateTimeException ex) {
                    d = null;
                }
                // 还没开始的时间没有数据，正在进行的截至今天。
                if (d != null && d.start().isAfter(today)) {
                    d = null;
                }
                return new Point(
                        m.end(),
                        d == null || !d.end().isAfter(today) ? d : new Dates(d.start(), today));
            }
        }
        return null;
    }

    private static @Nullable Matcher looking(Pattern p, String q, int from) {
        Matcher m = p.matcher(q).region(from, q.length()).useTransparentBounds(true);
        return m.lookingAt() ? m : null;
    }

    // ------------------------------------------------------------------ readings

    private static Map<Pattern, Reading> readings() {
        Map<Pattern, Reading> out = new LinkedHashMap<>();
        String notAfter = "(?<![0-9上下每近前个" + "一二三四五六七八九十])";
        out.put(
                Pattern.compile("(20[0-9]{2})[-/.]([0-9]{1,2})(?:[-/.]([0-9]{1,2}))?(?![0-9])"),
                (m, today, first) ->
                        m.group(3) == null
                                ? month(number(m, 1), number(m, 2))
                                : day(LocalDate.of(number(m, 1), number(m, 2), number(m, 3))));
        out.put(
                Pattern.compile(
                        "(?<![0-9.])([0-9]{1,2})([./])([0-9]{1,2})(?=\\s*[到至~～—–－-]\\s*[0-9]{1,2}\\2[0-9]{1,2}(?![0-9%万亿]))"),
                (m, today, first) -> dayOf(null, number(m, 1), number(m, 3), today, first));
        out.put(
                Pattern.compile("(?<![0-9./])([0-9]{1,2})/([0-9]{1,2})(?![0-9./%])"),
                (m, today, first) -> dayOf(null, number(m, 1), number(m, 2), today, first));
        // 1到3月。
        out.put(
                Pattern.compile(
                        notAfter + "(?:(" + YEAR + ")的?)?(" + NUMBER + ")月?" + TO + "(" + NUMBER
                                + ")月份?(?!" + NUMBER + "[日号])"),
                (m, today, first) ->
                        yearly(
                                m.group(1),
                                y ->
                                        new Dates(
                                                LocalDate.of(y, number(m, 2), 1),
                                                month(
                                                                number(m, 3) < number(m, 2)
                                                                        ? y + 1
                                                                        : y,
                                                                number(m, 3))
                                                        .end()),
                                today,
                                first));
        out.put(
                Pattern.compile(
                        notAfter
                                + "(?:("
                                + YEAR
                                + ")的?)?("
                                + NUMBER
                                + ")月份?(?:("
                                + NUMBER
                                + ")(?:[日号]|(?="
                                + TO
                                + NUMBER
                                + "[日号]))|([上中下])旬)?"),
                (m, today, first) -> {
                    int month = number(m, 2);
                    if (m.group(3) != null) {
                        return dayOf(m.group(1), month, number(m, 3), today, first);
                    }
                    String third = m.group(4);
                    return yearly(
                            m.group(1),
                            y -> third == null ? month(y, month) : third(y, month, third),
                            today,
                            first);
                });
        out.put(
                Pattern.compile(
                        "("
                                + MONTH_REF
                                + ")的?(?:("
                                + NUMBER
                                + ")(?:[日号]|(?="
                                + TO
                                + NUMBER
                                + "[日号]))|([上中下])旬)"),
                (m, today, first) -> {
                    LocalDate in = today.minusMonths(back(m.group(1)));
                    return m.group(2) == null
                            ? third(in.getYear(), in.getMonthValue(), m.group(3))
                            : day(in.withDayOfMonth(number(m, 2)));
                });
        longer(out);
        named(out);
        return out;
    }

    /** Halves, quarters and runs of months. */
    private static void longer(Map<Pattern, Reading> out) {
        out.put(
                Pattern.compile("(?:(" + YEAR + ")的?)?([上下])半年"),
                (m, today, first) ->
                        yearly(
                                m.group(1),
                                y -> months(y, m.group(2).equals("上") ? 1 : 7, 6),
                                today,
                                first));
        out.put(
                Pattern.compile(
                        "(?<!上个?|本|这个?|近|前)(?:("
                                + YEAR
                                + ")的?)?(?:第?([一二三四1-4])季度|[Qq]([1-4])(?![0-9]))"),
                (m, today, first) -> {
                    int quarter = TimePhrases.number(m.group(2) == null ? m.group(3) : m.group(2));
                    return yearly(m.group(1), y -> months(y, quarter * 3 - 2, 3), today, first);
                });
        out.put(
                Pattern.compile("(?:(" + YEAR + ")的?)?前([二两三23])季度"),
                (m, today, first) ->
                        yearly(
                                m.group(1),
                                y -> months(y, 1, 3 * TimePhrases.number(m.group(2))),
                                today,
                                first));
        out.put(
                Pattern.compile("(" + YEAR + ")的?前(" + NUMBER + "|两)个?月"),
                (m, today, first) ->
                        yearly(
                                m.group(1),
                                y -> months(y, 1, TimePhrases.number(m.group(2))),
                                today,
                                first));
    }

    /** Weekdays, named days and words for a time that cannot be told. */
    private static void named(Map<Pattern, Reading> out) {
        out.put(
                Pattern.compile(
                        "(?<!每|每个|各|各个)(上上|上|本|这)?个?(?:周|星期|礼拜)(末|[一二三四五六](?![共起直下个大种类名省项])|[天日](?![均报活环同趋走]))"),
                CalendarPhrases::weekday);
        out.put(
                Pattern.compile("上上个?(周|星期|礼拜|月|季度)(?![末一二三四五六天日0-9])"),
                (m, today, first) -> {
                    if (m.group(1).equals("月")) {
                        LocalDate in = today.minusMonths(2);
                        return month(in.getYear(), in.getMonthValue());
                    }
                    if (m.group(1).equals("季度")) {
                        LocalDate in = today.minusMonths(6);
                        return months(in.getYear(), (in.getMonthValue() - 1) / 3 * 3 + 1, 3);
                    }
                    LocalDate monday = monday(today).minusWeeks(2);
                    return new Dates(monday, monday.plusDays(6));
                });
        out.put(
                Pattern.compile("(大)?前天"),
                (m, today, first) -> day(today.minusDays(m.group(1) == null ? 2 : 3)));
        out.put(
                Pattern.compile("(去年|上个?季度|上个?月|上个?(?:周|星期|礼拜)|昨天)(?=至今|以来|到现在)"),
                (m, today, first) -> since(m.group(1), today));
        out.put(
                Pattern.compile("(大前年|前年|(?<![0-9])20[0-9]{2}年度?|(?<![0-9近])2[0-9]年)"),
                (m, today, first) ->
                        m.group(1).startsWith("大")
                                ? months(today.getYear() - 3, 1, 12)
                                : months(year(m.group(1).replace("度", ""), today), 1, 12));
        out.put(
                Pattern.compile(
                        "(?:("
                                + YEAR
                                + LEXICON.expand(
                                        ")的?)?(双十一|双11|双十二|双12|元旦节?|(?<![0-9于过])618(?![0-9元万单%]))(?:当天|那天|当日)?(?!期间|{{calendar.holiday}})")),
                (m, today, first) ->
                        switch (m.group(2)) {
                            case "元旦", "元旦节" -> dayOf(m.group(1), 1, 1, today, first);
                            case "618" -> dayOf(m.group(1), 6, 18, today, first);
                            case "双十二", "双12" -> dayOf(m.group(1), 12, 12, today, first);
                            default -> dayOf(m.group(1), 11, 11, today, first);
                        });
        out.put(
                Pattern.compile(
                        "(?<![0-9月一二三四五六七八九十])(" + NUMBER + ")(?:号(?![店线楼仓门机院馆厅])|日(?=[^均活报]|$))"),
                CalendarPhrases::monthDay);
        // 说的是时间，但算不出具体日期。
        out.put(
                Pattern.compile(
                        "(?:"
                                + YEAR
                                + "的?)?(?:(?:"
                                + HOLIDAY
                                + LEXICON.expand(
                                        ")(?:{{holiday.scope}})|(?:国庆节?|春节|五一|中秋节?|端午节?|清明节?))")
                                + (LEXICON.expand("|(?:最?近|前|这)几个?(?:{{calendar.unit}})"))
                                + ("|前" + COUNT + LEXICON.expand("+个?(?:{{calendar.unit}})"))
                                + "|(?:每个?|各个?)(?:周|星期|礼拜)(?:末|[一二三四五六日天](?![均报活环同趋走共]))"
                                + "|(?:[上本这去今]个?)?财年|年(?:初(?!至今|以来|到现在)|[底末])|月[初底末]|第"
                                + NUMBER
                                + "个?(?:周|星期)|(?:工作日|节假日)"),
                (m, today, first) -> null);
    }

    private static @Nullable Dates weekday(Matcher m, LocalDate today, @Nullable Dates first) {
        String prefix = m.group(1);
        boolean end = m.group(2).equals("末");
        int day = end ? 6 : "一二三四五六".contains(m.group(2)) ? TimePhrases.number(m.group(2)) : 7;
        LocalDate monday = monday(first != null && prefix == null ? first.start() : today);
        if (prefix != null) {
            monday = monday.minusWeeks(prefix.equals("上上") ? 2 : prefix.equals("上") ? 1 : 0);
        } else if (first == null) {
            if (monday.plusDays(day - 1L).isAfter(today)) {
                monday = monday.minusWeeks(1);
            }
        }
        LocalDate start = monday.plusDays(day - 1L);
        return new Dates(start, end ? start.plusDays(1) : start);
    }

    /** 12月1日到7日, or 15号 on its own: the latest one. */
    private static @Nullable Dates monthDay(Matcher m, LocalDate today, @Nullable Dates first) {
        int day = number(m, 1);
        if (first != null) {
            return day(first.start().withDayOfMonth(day));
        }
        if (m.group().endsWith("日")) {
            return null;
        }
        LocalDate in = today.withDayOfMonth(1);
        while (in.lengthOfMonth() < day || in.withDayOfMonth(day).isAfter(today)) {
            if (day > 31) {
                return null;
            }
            in = in.minusMonths(1);
        }
        return day(in.withDayOfMonth(day));
    }

    private static Dates since(String word, LocalDate today) {
        LocalDate start;
        if (word.equals("去年")) {
            start = LocalDate.of(today.getYear() - 1, 1, 1);
        } else if (word.equals("昨天")) {
            start = today.minusDays(1);
        } else if (word.endsWith("季度")) {
            LocalDate in = today.minusMonths(3);
            start = LocalDate.of(in.getYear(), (in.getMonthValue() - 1) / 3 * 3 + 1, 1);
        } else if (word.endsWith("月")) {
            start = today.minusMonths(1).withDayOfMonth(1);
        } else {
            start = monday(today).minusWeeks(1);
        }
        return new Dates(start, today);
    }

    private static @Nullable Dates dayOf(
            @Nullable String year, int month, int day, LocalDate today, @Nullable Dates first) {
        return yearly(year, y -> day(LocalDate.of(y, month, day)), today, first);
    }

    /** The period in the named year, the first one after a range's start, or the latest begun. */
    private static @Nullable Dates yearly(
            @Nullable String year, IntFunction<Dates> of, LocalDate today, @Nullable Dates first) {
        if (year != null) {
            return of.apply(year(year, today));
        }
        if (first != null) {
            Dates same = of.apply(first.start().getYear());
            return same.end().isBefore(first.start())
                    ? of.apply(first.start().getYear() + 1)
                    : same;
        }
        Dates same = of.apply(today.getYear());
        return same.start().isAfter(today) ? of.apply(today.getYear() - 1) : same;
    }

    private static int year(String word, LocalDate today) {
        return switch (word.charAt(0)) {
            case '去' -> today.getYear() - 1;
            case '前' -> today.getYear() - 2;
            case '今', '本' -> today.getYear();
            default -> {
                int y = Integer.parseInt(word.substring(0, word.length() - 1));
                yield y < 100 ? 2000 + y : y;
            }
        };
    }

    private static int back(String monthRef) {
        return monthRef.startsWith("上上") ? 2 : monthRef.startsWith("上") ? 1 : 0;
    }

    private static int number(Matcher m, int group) {
        return TimePhrases.number(m.group(group));
    }

    private static LocalDate monday(LocalDate d) {
        return d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    private static Dates day(LocalDate d) {
        return new Dates(d, d);
    }

    private static Dates month(int year, int month) {
        return months(year, month, 1);
    }

    private static Dates months(int year, int from, int count) {
        LocalDate start = LocalDate.of(year, from, 1);
        return new Dates(start, start.plusMonths(count).minusDays(1));
    }

    private static Dates third(int year, int month, String part) {
        LocalDate first = LocalDate.of(year, month, 1);
        return switch (part) {
            case "上" -> new Dates(first, first.plusDays(9));
            case "中" -> new Dates(first.plusDays(10), first.plusDays(19));
            default -> new Dates(first.plusDays(20), first.plusMonths(1).minusDays(1));
        };
    }
}
