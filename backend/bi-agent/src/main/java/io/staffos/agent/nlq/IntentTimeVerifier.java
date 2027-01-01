package io.staffos.agent.nlq;

import io.staffos.agent.nlq.IntentBindings.VerificationException;
import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.time.TimeResolver;
import io.staffos.query.time.Today;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 结构化语义意图的时间防幻觉、粒度守卫、追问继承与范围一致性校验器。 */
final class IntentTimeVerifier {
    private static final Set<String> RELATIVE_RANGES =
            Set.of(
                    "today",
                    "yesterday",
                    "this_week",
                    "last_week",
                    "this_month",
                    "last_month",
                    "this_quarter",
                    "last_quarter",
                    "this_year",
                    "ytd",
                    "last_year",
                    "last_n_days",
                    "last_n_weeks",
                    "last_n_months");
    private static final Set<String> GRAINS = Set.of("day", "week", "month", "quarter", "year");
    private static final Set<String> COMPARES = Set.of("dod", "wow", "mom", "yoy", "pop");
    private static final Set<String> DAY_KINDS =
            Set.of(TimeSpec.WORKDAY, TimeSpec.OFFDAY, TimeSpec.HOLIDAY);
    private static final Pattern ISO_OR_YEAR =
            Pattern.compile("(?i)(?:20[0-9]{2}(?:[-/年.]|[0-9]{0,2})|[0-9]{1,2}月[0-9]{0,2}[日号]?)");
    private static final Vocabulary TIME_WORDS = Vocabulary.of("time");
    private static final Pattern GRAIN_WORD = LanguageWindow.words(TIME_WORDS.rxGroup("grain"));
    private static final Pattern EXCLUDE =
            LanguageWindow.words(
                    "(?:"
                            + Vocabulary.of("conditions").rx("filter.exclude")
                            + "|not)\\s+(?:the\\s+)?(?:"
                            + TIME_WORDS.rxGroup("calendarKind")
                            + ")");
    private static final Pattern TREND_CUE = LanguageWindow.words(TIME_WORDS.rx("series.trend"));
    private static final Pattern MONTH_CUE = monthCuePattern();
    private static final String REMOVE = "(?:去掉|取消|不看|不要)(?:之前|刚才|原来)?的?(?:那个|这个)?";
    private static final Pattern DROP_GRAIN =
            Pattern.compile(
                    REMOVE + "(?:趋势|走势|分期|按[日天周月季年]度?(?:分组|统计|趋势)?)|不按[日天周月季年]度?(?:分组|统计|趋势)?");
    private static final Pattern DROP_COMPARE =
            Pattern.compile(REMOVE + "(?:同期对比|同期|同比|[日周月]?环比|对比)");
    private static final Pattern CALENDAR_DAY =
            LanguageWindow.words(TIME_WORDS.rxGroup("calendarKind"));
    private static final Pattern COUNTED_DAYS =
            LanguageWindow.words(
                    "(?:[0-9]+|(?:"
                            + TIME_WORDS.rx("rolling.start")
                            + ")(?: +[a-z0-9]+)?) +(?:"
                            + TIME_WORDS.rxGroup("calendarKind")
                            + ")");

    private IntentTimeVerifier() {}

    record ResolvedTimeIntent(
            @Nullable Dates dates,
            @Nullable String relative,
            @Nullable Integer n,
            @Nullable String grain,
            @Nullable String compare,
            @Nullable String days,
            @Nullable String cutoffPeriod) {}

    private record TimeRangeValues(
            @Nullable Dates dates, @Nullable String relative, @Nullable Integer n) {}

    static ResolvedTimeIntent verify(
            String question,
            SemanticIntent.@Nullable TimeIntent time,
            Turn turn,
            boolean followUp,
            LanguageCatalog catalog,
            Today queries) {
        Day day = Day.of(queries, catalog.scope());
        question = maskGroupPrefixes(question, catalog);
        question = TimePhrases.compared(question, day);
        if (question.matches("(?s).*(?:不要|别|不)(?:取消|去掉|移除).*")) {
            throw new VerificationException("请明确要保留的条件");
        }
        if (COUNTED_DAYS.matcher(question).find()) {
            throw new VerificationException("无法核实按日历类型计数的时间范围");
        }
        if (TimePhrases.without(question, day)
                .matches("(?isu).*(?:\\bweek(?:end|day)s?\\b|周末|星期[六日天]).*")) {
            throw new VerificationException("自然星期不能替换成含调休的日历口径");
        }
        // 日历类型由 resolveDays 单独校验，不能把“近几个工作日”简化成自然日。
        String window =
                LanguageWindow.joinDateIntervals(
                        LanguageWindow.COMPARE.matcher(question).replaceAll(" "));
        String periods =
                TimeChoice.RECENT_DAYS.matcher(window).find()
                        ? window
                        : window.replaceAll("非?工作日|休息日|法定假日|节假日", " ");
        if (TimePhrases.unsupported(periods, day) != null) {
            throw new VerificationException("请先明确无法解析的时间范围");
        }
        TimePhrases.Range askedRange = TimePhrases.range(periods, day);
        if (askedRange != null) {
            if (!TimePhrases.oneRangeEach(periods, periods, day).isEmpty()
                    || hasNonPhraseTimeCue(TimePhrases.without(periods, day))) {
                throw new VerificationException("请明确唯一的时间范围");
            }
        } else if (hasNonPhraseTimeCue(window)) {
            var range = LanguageWindow.singlePeriod(window, day.date());
            if (range == null
                    || MONTH_CUE.matcher(window).find()
                    || ISO_OR_YEAR.matcher(window).find()) {
                throw new VerificationException("无法确认唯一的时间范围");
            }
            askedRange = new TimePhrases.Range(range.relative(), range.n(), Dates.of(range), "");
        }
        QuestionFrame prev = followUp ? turn.previous() : null;
        var range = parseTimeRange(askedRange, day, time, prev);
        var effective =
                askedRange == null && prev != null ? TimePhrases.Range.of(prev) : askedRange;
        String grain = resolveGrain(question, effective, time == null ? null : time.grain(), prev);
        String compare =
                resolveCompare(
                        question, askedRange, day, time == null ? null : time.compare(), prev);
        String days = resolveDays(question, time == null ? null : time.days(), prev);
        String cutoff = effective == null ? null : effective.cutoffPeriod();
        return new ResolvedTimeIntent(
                range.dates(), range.relative(), range.n(), grain, compare, days, cutoff);
    }

    /** 只掩蔽被同一位置的授权分组名覆盖的时间词，不影响另外明确指定的粒度。 */
    private static String maskGroupPrefixes(String text, LanguageCatalog catalog) {
        return GRAIN_WORD
                .matcher(text)
                .replaceAll(hit ->
                        catalog.partOfGroup(text, hit.start(), hit.end())
                                ? " ".repeat(hit.end() - hit.start())
                                : java.util.regex.Matcher.quoteReplacement(hit.group()));
    }

    private static @Nullable String resolveGrain(
            String question,
            TimePhrases.@Nullable Range askedRange,
            @Nullable String rawGrain,
            @Nullable QuestionFrame prev) {
        String grain = validatedEnum(rawGrain, GRAINS, "不支持的时间粒度: ");
        String remaining = DROP_GRAIN.matcher(question).replaceAll(" ");
        boolean dropped = !remaining.equals(question);
        String explicitGrain = explicitGrain(remaining, askedRange);
        String old = prev != null && !dropped ? prev.grain() : null;
        String required = explicitGrain == null ? old : explicitGrain;
        String actual = grain == null ? old : grain;
        if (!Objects.equals(required, actual)) {
            if (required == null) {
                throw new VerificationException("原问题未要求按时间粒度分期或看趋势，请省略 time.grain");
            }
            throw new VerificationException("time.grain 与原问题要求的粒度(" + required + ")不一致");
        }
        return actual;
    }

    private static @Nullable String resolveCompare(
            String question,
            TimePhrases.@Nullable Range askedRange,
            Day day,
            @Nullable String rawCompare,
            @Nullable QuestionFrame prev) {
        String compare = validatedEnum(rawCompare, COMPARES, "不支持的对比方式: ");
        String remaining = DROP_COMPARE.matcher(question).replaceAll(" ");
        boolean dropped = !remaining.equals(question);
        var period = askedRange == null && prev != null ? TimePhrases.Range.of(prev) : askedRange;
        String expected = explicitCompare(remaining, period, day);
        String prevCompare = !dropped && prev != null ? prev.compare() : null;
        var oldRange = prev == null ? null : TimePhrases.Range.of(prev);
        if (prevCompare != null
                && askedRange != null
                && !"yoy".equals(prevCompare)
                && (oldRange == null || !askedRange.samePeriod(oldRange))) {
            prevCompare = TimePhrases.previous(askedRange, day);
        }
        String required = expected == null ? prevCompare : expected;
        String actual = compare == null ? prevCompare : compare;
        if (!Objects.equals(required, actual)) {
            if (compare == null) {
                throw new VerificationException("原问题明确要求 " + expected + " 同期对比，请提供 time.compare");
            }
            if (required == null) {
                throw new VerificationException("原问题未要求同期对比，请省略 time.compare");
            }
            throw new VerificationException(
                    "time.compare(" + compare + ") 与原问题要求的对比方式(" + required + ")不一致");
        }
        return actual;
    }

    private static @Nullable String explicitCompare(
            String question, TimePhrases.@Nullable Range period, Day day) {
        if (TimePhrases.unsupportedCompare(question, period, day) != null
                || period == null && TimePhrases.needsCompareUnit(question)) {
            throw new VerificationException("无法核实对比周期，请明确期间和比较方式");
        }
        String asked = TimePhrases.compare(question, period, day);
        checkReference(question, period, day, asked);
        var matcher = LanguageWindow.COMPARE.matcher(question);
        if (!matcher.find()) {
            if (LanguageWindow.words(TIME_WORDS.rx("comparison.start")).matcher(question).find()) {
                throw new VerificationException("无法核实对比周期");
            }
            return asked;
        }
        var relative = matcher.group("relative");
        String mode =
                relative == null
                        ? TIME_WORDS.meaning("compare", matcher.group())
                        : TIME_WORDS.meaning("relative", relative);
        if (relative == null && "previous".equals(mode) && asked != null) {
            mode = asked;
        } else if ("previous".equals(mode)) {
            mode = period == null ? null : TimePhrases.previous(period, day);
        }
        if (mode == null
                || !COMPARES.contains(mode)
                || matcher.find()
                || asked != null && !asked.equals(mode)) {
            throw new VerificationException("无法确认唯一的对比方式，请明确比较周期");
        }
        return mode;
    }

    /** 对照期必须与主期间相邻且单位一致，不能只根据主期间推测比较方式。 */
    private static void checkReference(
            String text, TimePhrases.@Nullable Range period, Day day, @Nullable String mode) {
        var references = TimePhrases.COMPARED_WITH.matcher(text);
        if (!references.find()) {
            return;
        }
        String word = references.group();
        if (references.find() || mode == null) {
            throw new VerificationException("请指定唯一可核实的参照期间");
        }
        if ("yoy".equals(mode) && (word.contains("去年") || word.contains("上年"))) {
            return;
        }
        if (period == null || period.cutoffPeriod() != null) {
            throw new VerificationException("无法核实参照期间");
        }
        var reference = TimePhrases.range(word, day);
        String before = reference == null ? null : reference.relative();
        String current = period.relative();
        boolean matches =
                switch (mode) {
                    case "mom" -> "this_month".equals(current) && "last_month".equals(before);
                    case "wow" -> "this_week".equals(current) && "last_week".equals(before);
                    case "dod" ->
                            "today".equals(current) && "yesterday".equals(before)
                                    || "yesterday".equals(current) && word.endsWith("前天")
                                    || word.endsWith("前一天");
                    default -> false;
                };
        if (!matches) {
            throw new VerificationException("参照期间与查询的对比范围不一致");
        }
    }

    private static @Nullable String resolveDays(
            String question, @Nullable String rawDays, @Nullable QuestionFrame prev) {
        String days = validatedEnum(rawDays, DAY_KINDS, "不支持的日历类型: ");
        String remaining = HolidayPhrases.EVERY_DAY.matcher(question).replaceAll(" ");
        boolean everyDay = !remaining.equals(question);
        String asked = askedDayKind(remaining);
        String prior = prev != null && !everyDay ? prev.extra().days() : null;
        String expected = asked == null ? prior : asked;
        String actual = days == null ? prior : days;
        if (!Objects.equals(expected, actual)) {
            if (expected == null) {
                throw new VerificationException("原问题未指定日历类型，请省略 time.days");
            }
            if (actual == null) {
                throw new VerificationException("原问题明确要求按 " + expected + " 日历口径统计，请提供 time.days");
            }
            throw new VerificationException(
                    "time.days(" + actual + ") 与原问题要求的日历口径(" + expected + ")不一致");
        }
        return actual;
    }

    private static @Nullable String explicitGrain(
            String question, TimePhrases.@Nullable Range askedRange) {
        var words = GRAIN_WORD.matcher(question);
        if (!words.find()) {
            return TimePhrases.grain(TREND_CUE.matcher(question).replaceAll("趋势"), askedRange);
        }
        String grain = TIME_WORDS.meaning("grain", words.group());
        while (words.find()) {
            if (!grain.equals(TIME_WORDS.meaning("grain", words.group()))) {
                throw new VerificationException("请明确唯一的时间粒度");
            }
        }
        return grain;
    }

    private static @Nullable String askedDayKind(String question) {
        var kinds = new java.util.LinkedHashSet<String>();
        String requested = HolidayPhrases.requested(question).kind();
        if (requested != null) {
            kinds.add(requested);
        } else if (question.matches("(?s).*(?:工作日|休息日|法定假日|节假日).*")) {
            throw new VerificationException("无法核实日历口径");
        }
        var day = CALENDAR_DAY.matcher(question);
        while (day.find()) {
            kinds.add(TIME_WORDS.meaning("calendarKind", day.group()));
        }
        if (kinds.size() > 1 || EXCLUDE.matcher(question).find()) {
            throw new VerificationException("请明确唯一的日历口径");
        }
        return kinds.isEmpty() ? null : kinds.getFirst();
    }

    private static boolean hasRange(SemanticIntent.TimeIntent time) {
        String relative = time.range();
        boolean absolute = time.start() != null || time.end() != null;
        if (relative != null && absolute) {
            throw new VerificationException("绝对日期与相对时间范围不能同时指定");
        }
        if (time.n() != null && (relative == null || !relative.startsWith("last_n_"))) {
            throw new VerificationException("仅滚动时间范围可以指定期数");
        }
        return relative != null || absolute;
    }

    private static TimeRangeValues parseTimeRange(
            TimePhrases.@Nullable Range askedRange,
            Day day,
            SemanticIntent.@Nullable TimeIntent time,
            @Nullable QuestionFrame prev) {
        if (time == null || !hasRange(time)) {
            if (askedRange != null) {
                throw new VerificationException("原问题明确提及了时间范围，必须提供对应的 time 字段和起止范围");
            }
            return prev == null
                    ? new TimeRangeValues(null, null, null)
                    : new TimeRangeValues(prev.dates(), prev.range(), prev.n());
        }
        TimeRangeValues resolved =
                time.start() != null || time.end() != null
                        ? parseAbsoluteRange(time.start(), time.end())
                        : parseRelativeRange(time.range(), time.n());
        if (askedRange == null) {
            if (prev == null) {
                throw new VerificationException("原问题未指定时间范围，不得自行补充 time.range");
            }
            if (!matchesPrevious(resolved, prev)) {
                throw new VerificationException("追问未提及时间变更，必须沿用上一轮的时间范围");
            }
            return new TimeRangeValues(prev.dates(), prev.range(), prev.n());
        }
        verifyMatchesAskedRange(askedRange, resolved, day);
        // 即使本期起止日相同，连续天数和自然月的上一期也可能不同。
        return new TimeRangeValues(askedRange.dates(), askedRange.relative(), askedRange.n());
    }

    private static boolean matchesPrevious(TimeRangeValues resolved, QuestionFrame prev) {
        return sameDates(resolved.dates(), prev.dates())
                && Objects.equals(resolved.relative(), prev.range())
                && Objects.equals(resolved.n(), prev.n());
    }

    private static boolean sameDates(@Nullable Dates a, @Nullable Dates b) {
        if (a == null || b == null) {
            return a == b;
        }
        return a.start().equals(b.start()) && a.end().equals(b.end());
    }

    private static void verifyMatchesAskedRange(
            TimePhrases.Range asked, TimeRangeValues actual, Day day) {
        Dates askedDates = asked.dates();
        String askedRelative = asked.relative();
        Dates actualDates = actual.dates();
        String actualRelative = actual.relative();
        if (!asked.known() || actualDates == null && actualRelative == null) {
            throw new VerificationException("无法核实时间范围");
        }
        var expTr =
                askedDates != null
                        ? askedDates.range()
                        : TimeSpec.TimeRange.relative(askedRelative, asked.n());
        var actTr =
                actualDates != null
                        ? actualDates.range()
                        : TimeSpec.TimeRange.relative(actualRelative, actual.n());
        var utc = ZoneOffset.UTC;
        var clock = Clock.fixed(day.date().atStartOfDay(utc).toInstant(), utc);
        var resolver = new TimeResolver(clock, utc, 1);
        var exp = resolver.resolve(new TimeSpec(null, null, expTr, List.of(), null, null, null));
        var act = resolver.resolve(new TimeSpec(null, null, actTr, List.of(), null, null, null));
        if (!exp.start().equals(act.start()) || !exp.end().equals(act.end())) {
            throw new VerificationException("时间范围与原问题指定的时间段冲突，请严格按原问题时间段设置 time");
        }
    }

    private static TimeRangeValues parseAbsoluteRange(
            @Nullable String startText, @Nullable String endText) {
        if (startText == null || endText == null) {
            throw new VerificationException("绝对日期范围必须同时提供 start 和 end");
        }
        try {
            LocalDate start = LocalDate.parse(startText);
            LocalDate end = LocalDate.parse(endText);
            if (start.isAfter(end)) {
                throw new VerificationException("开始日期不能晚于结束日期");
            }
            return new TimeRangeValues(new Dates(start, end), null, null);
        } catch (DateTimeParseException ex) {
            throw new VerificationException("无效的日期格式，应为 YYYY-MM-DD");
        }
    }

    private static TimeRangeValues parseRelativeRange(
            @Nullable String rawRange, @Nullable Integer rawN) {
        String key = Objects.toString(rawRange, "").strip().toLowerCase(Locale.ROOT);
        if (!RELATIVE_RANGES.contains(key)) {
            throw new VerificationException("不支持的相对时间范围: " + key);
        }
        Integer n = null;
        if (key.startsWith("last_n_")) {
            if (rawN == null || rawN < 1 || rawN > 3660) {
                throw new VerificationException("相对滚动时间 " + key + " 需要有效的正整数 n");
            }
            n = rawN;
        }
        return new TimeRangeValues(null, key, n);
    }

    private static @Nullable String validatedEnum(
            @Nullable String raw, Set<String> allowed, String errorPrefix) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.strip().toLowerCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new VerificationException(errorPrefix + normalized);
        }
        return normalized;
    }

    private static boolean hasNonPhraseTimeCue(String question) {
        return ISO_OR_YEAR.matcher(question).find()
                || MONTH_CUE.matcher(question).find()
                || LanguageWindow.mentionsPeriod(question);
    }

    private static Pattern monthCuePattern() {
        List<String> names = new ArrayList<>();
        for (var month : java.time.Month.values()) {
            String full = month.name().toLowerCase(Locale.ROOT);
            names.add(full);
            if (full.length() > 3) {
                names.add(full.substring(0, 3));
            }
        }
        return Pattern.compile("(?i)\\b(?:" + String.join("|", names) + ")\\b");
    }
}
