package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 时间表达仅来自原句；相对时间沿用现有查询时钟，绝对区间须完整、不含未来日期。 */
record LanguageWindow(
        String remaining,
        @Nullable TimeRange range,
        @Nullable String comparison,
        @Nullable String grain) {

    private static final Vocabulary TIME = Vocabulary.of("time");
    private static final String ISO = "20[0-9]{2}-[0-9]{2}-[0-9]{2}";
    private static final String COUNT = "[1-9][0-9]{0,2}";
    private static final String DATES =
            "(?:%s *)?(?<start>%s)(?: *%s *(?<end>%s))?"
                    .formatted(TIME.words("date.start"), ISO, TIME.rx("date.end"), ISO);
    private static final String MONTH =
            "(?<year>20[0-9]{2})(?:-(?<isoMonth>[0-9]{2})|%s(?<month>[0-9]{1,2})%s)"
                    .formatted(TIME.rx("calendar.year"), TIME.rx("calendar.month"));
    private static final Pattern PERIOD =
            words(
                    String.join(
                            "|",
                            DATES,
                            MONTH,
                            "(?<span>" + rolling(TIME) + ")",
                            TIME.rxGroup("period")));
    static final Pattern COMPARE =
            words(
                    "%s +(?:%s +)?(?<relative>%s)|%s"
                            .formatted(
                                    TIME.rx("comparison.start"), TIME.rx("comparison.article"),
                                    TIME.rxGroup("relative"), TIME.rxGroup("compare")));
    private static final Pattern GRAIN = words(TIME.rxGroup("grain"));
    private static final Pattern UNIT = words(TIME.rxGroup("span"));
    private static final Pattern NUMBER = Pattern.compile(COUNT);
    private static final Pattern SUFFIX =
            Pattern.compile("(?iu)^" + TIME.rx("date.possessive") + "(?= .+)");

    private static final Vocabulary FOREIGN = TIME.except("zh", "und");
    private static final Pattern FOREIGN_TIME =
            words(
                    String.join(
                            "|",
                            FOREIGN.rxGroup("period"),
                            FOREIGN.rxGroup("grain"),
                            FOREIGN.rxGroup("compare"),
                            FOREIGN.rx("comparison.start"),
                            rolling(FOREIGN),
                            "(?:%s|%s) +20[0-9]{2}"
                                    .formatted(
                                            FOREIGN.rx("date.start"),
                                            FOREIGN.rx("date.preposition"))));
    private static final Pattern MIXED_PERIOD = words(TIME.rxGroup("period"));
    private static final Pattern COMPOUND_WORD =
            Pattern.compile("\\p{IsLatin}{2,}+ +\\p{IsLatin}{2,}+");

    /** 滚动窗口允许数量前置或居中。只有词包明确允许时才能省略范围标记。 */
    private static String rolling(Vocabulary v) {
        var patterns = new java.util.ArrayList<String>();
        String units = v.rxGroup("span");
        patterns.add("%s *%s *%s".formatted(v.words("rolling.start"), COUNT, units));
        if (v.has("rolling.qualifier")) {
            String article =
                    v.has("rolling.article") ? "(?:" + v.words("rolling.article") + " +)?" : "";
            patterns.add(
                    "%s%s +%s +%s".formatted(article, COUNT, v.words("rolling.qualifier"), units));
        }
        if (v.has("rolling.bare")) {
            patterns.add(COUNT + " *" + v.rx("rolling.bare"));
        }
        return String.join("|", patterns);
    }

    /** 仅有默认中文时仍交给原始入口，其他语言共用时间语义分类。 */
    static boolean signal(String text) {
        if (FOREIGN_TIME.matcher(text).find()) {
            return true;
        }
        var window = MIXED_PERIOD.matcher(text);
        return window.find() && COMPOUND_WORD.matcher(text).find(window.end());
    }

    static Pattern words(String expressions) {
        return Pattern.compile(
                Vocabulary.boundary(expressions), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    static @Nullable LanguageWindow read(String text, LocalDate now, LanguageCatalog catalog) {
        try {
            var compare = COMPARE.matcher(text);
            String shift = null;
            if (compare.find()) {
                String relative = compare.group("relative");
                shift =
                        relative == null
                                ? TIME.meaning("compare", compare.group())
                                : TIME.meaning("relative", relative);
                if (shift.isEmpty() || compare.find()) {
                    return null;
                }
                text = compare.replaceFirst(" ");
            }
            var period = PERIOD.matcher(text);
            TimeRange range = null;
            if (period.find()) {
                range = range(period, now);
                int periodStart = period.start();
                int after = period.end();
                if (range == null || period.find()) {
                    return null;
                }
                // 仅消费紧跟完整时间窗的所有格，保留名称和成员中的撇号。
                var suffix = SUFFIX.matcher(text.substring(after));
                if (suffix.find()) {
                    after += suffix.end();
                }
                text = text.substring(0, periodStart) + " " + text.substring(after);
            }
            return withGrain(text, range, shift, catalog);
        } catch (DateTimeException | NumberFormatException invalid) {
            return null;
        }
    }

    /** 与授权字段名称竞争的时间词不能先截断列名。只屏蔽被命名维度覆盖的那一次命中。 */
    private static @Nullable LanguageWindow withGrain(
            String text,
            @Nullable TimeRange range,
            @Nullable String shift,
            LanguageCatalog catalog) {
        var groups = GRAIN.matcher(text);
        String grain = null;
        int start = 0;
        int end = 0;
        while (groups.find()) {
            if (catalog.partOfGroup(text, groups.start(), groups.end())) {
                continue;
            }
            if (grain != null) {
                return null;
            }
            grain = TIME.meaning("grain", groups.group());
            if (grain.isEmpty()) {
                return null;
            }
            start = groups.start();
            end = groups.end();
        }
        return new LanguageWindow(
                grain == null ? text : text.substring(0, start) + " " + text.substring(end),
                range,
                shift,
                grain);
    }

    // 保留窗口线索，即使数量或单位尚不能由 PERIOD 解析，也不能丢掉时间要求。
    private static final Pattern ROLLING_CUE =
            words(
                    FOREIGN.rx("rolling.start")
                            + "|"
                            + FOREIGN.rx("rolling.qualifier")
                            + "|(?:近|过去)(?=\\s*[0-9])");

    static boolean mentionsPeriod(String text) {
        return PERIOD.matcher(text).find() || ROLLING_CUE.matcher(text).find();
    }

    /** 仅统一完整日期区间的连接词，其余条件交给原有的多期间和不完整日期校验。 */
    static String joinDateIntervals(String text) {
        return PERIOD.matcher(text)
                .replaceAll(m ->
                        m.group("end") == null
                                ? Matcher.quoteReplacement(m.group())
                                : m.group("start") + "至" + m.group("end"));
    }

    /** 验证模型候选时也按完整时间短语绑定，不能仅消费滚动窗口的起始词。 */
    static @Nullable TimeRange singlePeriod(String text, LocalDate now) {
        var term = PERIOD.matcher(text);
        try {
            if (!term.find()) {
                return null;
            }
            var result = range(term, now);
            return mentionsPeriod(term.replaceFirst(" ")) ? null : result;
        } catch (DateTimeException | NumberFormatException invalid) {
            return null;
        }
    }

    private static @Nullable TimeRange range(Matcher term, LocalDate now) {
        var from = term.group("start");
        if (from != null) {
            LocalDate start = LocalDate.parse(from);
            String until = term.group("end");
            LocalDate end = until == null ? start : LocalDate.parse(until);
            return end.isAfter(now) || start.isAfter(end) ? null : TimeRange.absolute(start, end);
        }
        var year = term.group("year");
        if (year != null) {
            String iso = term.group("isoMonth");
            var ym =
                    YearMonth.of(
                            Integer.parseInt(year),
                            Integer.parseInt(iso == null ? term.group("month") : iso));
            return ym.atEndOfMonth().isAfter(now)
                    ? null
                    : TimeRange.absolute(ym.atDay(1), ym.atEndOfMonth());
        }
        var span = term.group("span");
        if (span != null) {
            var count = NUMBER.matcher(span);
            var unit = UNIT.matcher(span);
            if (!count.find() || !unit.find()) {
                return null;
            }
            String code = TIME.meaning("span", unit.group());
            return TimeRange.relative("last_n_" + code, Integer.parseInt(count.group()));
        }
        return relative(term.group(), now);
    }

    static @Nullable TimeRange relative(String term, LocalDate now) {
        String name = TIME.meaning("period", term);
        if (name.equals("day_minus_two") || name.equals("day_minus_three")) {
            var date = now.minusDays(name.equals("day_minus_three") ? 3 : 2);
            return TimeRange.absolute(date, date);
        }
        return name.isEmpty() ? null : TimeRange.relative(name, null);
    }

    @Nullable String comparisonFor(TimeRange selected, Day day) {
        String old =
                TimePhrases.previous(
                        new TimePhrases.Range(
                                selected.relative(), selected.n(), Dates.of(selected), ""),
                        day);
        if ("previous".equals(comparison)) {
            return old;
        }
        if ("yoy".equals(comparison) || comparison == null || comparison.equals(old)) {
            return comparison;
        }
        return null;
    }
}
