package io.staffos.agent.nlq;

import io.staffos.agent.nlq.IntentBindings.VerificationException;
import io.staffos.common.Scope;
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
            LanguageWindow.words(Vocabulary.of("conditions").rx("filter.exclude") + "|not");
    private static final Pattern TREND_CUE = Pattern.compile("(?iu)趋势|走势|曲线|trend|over\\s+time");
    private static final Pattern MONTH_CUE = monthCuePattern();
    private static final Pattern DROP_GRAIN =
            Pattern.compile("(?:去掉|取消|不看|不按)[^，,。；;]{0,6}(?:趋势|走势|分期|[日天周月季年])");
    private static final Pattern DROP_COMPARE =
            Pattern.compile("(?:去掉|取消|不看|不要)[^，,。；;]{0,6}(?:同期|同比|环比|对比)");
    private static final Pattern EN_WORKDAY = Pattern.compile("(?i)\\bworkdays?\\b");
    private static final Pattern EN_OFFDAY = Pattern.compile("(?i)\\boffdays?\\b");
    private static final Pattern EN_HOLIDAY = Pattern.compile("(?i)\\bholidays?\\b");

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
            Scope scope,
            Today queries) {
        Day day = Day.of(queries, scope);
        // 日历类型由 resolveDays 单独校验，不能把“近几个工作日”简化成自然日。
        String window = LanguageWindow.COMPARE.matcher(question).replaceAll(" ");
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
        boolean mentionedTime = askedRange != null;
        QuestionFrame prev = turn.previous();
        TimeRangeValues range =
                time == null
                        ? handleOmittedRange(prev, followUp, mentionedTime)
                        : parseTimeRange(askedRange, day, time, turn, followUp, mentionedTime);
        String grain =
                resolveGrain(
                        question, askedRange, time == null ? null : time.grain(), prev, followUp);
        String compare =
                resolveCompare(
                        question,
                        askedRange,
                        day,
                        time == null ? null : time.compare(),
                        prev,
                        followUp);
        String days = resolveDays(question, time == null ? null : time.days(), prev, followUp);
        String cutoff = resolveCutoff(askedRange, range.dates(), prev, followUp, mentionedTime);
        return new ResolvedTimeIntent(
                range.dates(), range.relative(), range.n(), grain, compare, days, cutoff);
    }

    private static @Nullable String resolveGrain(
            String question,
            TimePhrases.@Nullable Range askedRange,
            @Nullable String rawGrain,
            @Nullable QuestionFrame prev,
            boolean followUp) {
        String grain = validatedEnum(rawGrain, GRAINS, "不支持的时间粒度: ");
        boolean dropped = DROP_GRAIN.matcher(question).find();
        String explicitGrain = dropped ? null : explicitGrain(question, askedRange);
        if (grain == null) {
            String prevGrain = followUp && prev != null && !dropped ? prev.grain() : null;
            if (explicitGrain != null && !explicitGrain.equals(prevGrain)) {
                throw new VerificationException(
                        "原问题明确要求按 " + explicitGrain + " 粒度统计，请提供 time.grain");
            }
            return prevGrain;
        }
        if (dropped) {
            throw new VerificationException("原问题已取消按时间分期或趋势统计，请省略 time.grain");
        }
        if (explicitGrain != null && !explicitGrain.equals(grain)) {
            throw new VerificationException(
                    "time.grain(" + grain + ") 与原问题要求的粒度(" + explicitGrain + ")不一致");
        }
        if (explicitGrain == null
                && !TREND_CUE.matcher(question).find()
                && (!followUp || prev == null || !grain.equals(prev.grain()))) {
            throw new VerificationException("原问题未要求按时间粒度分期或看趋势，请省略 time.grain");
        }
        return grain;
    }

    private static @Nullable String resolveCompare(
            String question,
            TimePhrases.@Nullable Range askedRange,
            Day day,
            @Nullable String rawCompare,
            @Nullable QuestionFrame prev,
            boolean followUp) {
        String compare = validatedEnum(rawCompare, COMPARES, "不支持的对比方式: ");
        boolean dropped = DROP_COMPARE.matcher(question).find();
        var period =
                askedRange == null && followUp && prev != null
                        ? TimePhrases.Range.of(prev)
                        : askedRange;
        String expected = dropped ? null : explicitCompare(question, period, day);
        String prevCompare = !dropped && followUp && prev != null ? prev.compare() : null;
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
        String asked = TimePhrases.compare(question, period, day);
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

    private static @Nullable String resolveDays(
            String question,
            @Nullable String rawDays,
            @Nullable QuestionFrame prev,
            boolean followUp) {
        String days = validatedEnum(rawDays, DAY_KINDS, "不支持的日历类型: ");
        boolean everyDay = HolidayPhrases.EVERY_DAY.matcher(question).find();
        String asked = everyDay ? null : askedDayKind(question);
        String prior = followUp && prev != null && !everyDay ? prev.extra().days() : null;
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
        String fromPhrases = TimePhrases.grain(question, askedRange);
        if (fromPhrases != null) {
            return fromPhrases;
        }
        var m = GRAIN_WORD.matcher(question);
        return m.find() ? TIME_WORDS.meaning("grain", m.group()) : null;
    }

    private static @Nullable String askedDayKind(String question) {
        if (question.matches("(?isu).*(?:\\bweek(?:end|day)s?\\b|周末|星期[六日天]).*")) {
            throw new VerificationException("自然星期不能替换成含调休的日历口径");
        }
        var kinds = new java.util.LinkedHashSet<String>();
        String requested = HolidayPhrases.requested(question).kind();
        if (requested != null) {
            kinds.add(requested);
        } else if (question.matches("(?s).*(?:工作日|休息日|法定假日|节假日).*")) {
            throw new VerificationException("无法核实日历口径");
        }
        if (EN_WORKDAY.matcher(question).find()) {
            kinds.add(TimeSpec.WORKDAY);
        }
        if (EN_OFFDAY.matcher(question).find()) {
            kinds.add(TimeSpec.OFFDAY);
        }
        if (EN_HOLIDAY.matcher(question).find()) {
            kinds.add(TimeSpec.HOLIDAY);
        }
        if (kinds.size() > 1 || !kinds.isEmpty() && EXCLUDE.matcher(question).find()) {
            throw new VerificationException("请明确唯一的日历口径");
        }
        return kinds.isEmpty() ? null : kinds.getFirst();
    }

    private static TimeRangeValues parseTimeRange(
            TimePhrases.@Nullable Range askedRange,
            Day day,
            SemanticIntent.TimeIntent time,
            Turn turn,
            boolean followUp,
            boolean mentionedTime) {
        QuestionFrame prev = turn.previous();
        boolean hasRange = time.range() != null || time.start() != null || time.end() != null;
        if (!hasRange) {
            return handleOmittedRange(prev, followUp, mentionedTime);
        }
        if ((!followUp || prev == null) && !mentionedTime) {
            throw new VerificationException("原问题未指定时间范围，不得自行补充 time.range");
        }
        TimeRangeValues resolved =
                time.start() != null || time.end() != null
                        ? parseAbsoluteRange(time.start(), time.end())
                        : parseRelativeRange(time.range(), time.n());
        if (followUp && prev != null && !mentionedTime) {
            if (!matchesPrevious(resolved, prev)) {
                throw new VerificationException("追问未提及时间变更，必须沿用上一轮的时间范围");
            }
            Dates prevDates = prev.dates();
            if (prevDates != null && prevDates.holiday() != null && resolved.dates() != null) {
                resolved = new TimeRangeValues(prevDates, null, null);
            }
        }
        verifyMatchesAskedRange(askedRange, resolved, day);
        Dates askedDates = askedRange == null ? null : askedRange.dates();
        if (askedDates != null && askedDates.holiday() != null) {
            resolved = new TimeRangeValues(askedDates, null, null);
        }
        return resolved;
    }

    private static TimeRangeValues handleOmittedRange(
            @Nullable QuestionFrame prev, boolean followUp, boolean mentionedTime) {
        if (mentionedTime) {
            throw new VerificationException("原问题明确提及了时间范围，必须提供对应的 time 字段和起止范围");
        }
        if (followUp && prev != null) {
            return new TimeRangeValues(prev.dates(), prev.range(), prev.n());
        }
        return new TimeRangeValues(null, null, null);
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
            TimePhrases.@Nullable Range asked, TimeRangeValues actual, Day day) {
        if (asked == null) {
            return;
        }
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
        boolean matches =
                exp.start().equals(act.start())
                        && (exp.end().equals(act.end())
                                || isSameOpenCalendarPeriod(asked, day, exp.end(), act.end()));
        if (!matches) {
            throw new VerificationException("时间范围与原问题指定的时间段冲突，请严格按原问题时间段设置 time");
        }
    }

    private static boolean isSameOpenCalendarPeriod(
            TimePhrases.Range asked, Day day, LocalDate expEnd, LocalDate actEnd) {
        if (!actEnd.isAfter(expEnd)) {
            return false;
        }
        String rel = asked.relative();
        if ("this_year".equals(rel) || "ytd".equals(rel)) {
            return actEnd.equals(LocalDate.of(expEnd.getYear(), 12, 31));
        }
        if ("this_month".equals(rel)) {
            return actEnd.equals(expEnd.withDayOfMonth(expEnd.lengthOfMonth()));
        }
        if ("this_quarter".equals(rel)) {
            int qEndMonth = ((expEnd.getMonthValue() - 1) / 3 + 1) * 3;
            LocalDate qEnd = LocalDate.of(expEnd.getYear(), qEndMonth, 1);
            return actEnd.equals(qEnd.withDayOfMonth(qEnd.lengthOfMonth()));
        }
        Dates askedDates = asked.dates();
        return askedDates != null
                && asked.label().matches("[0-9]{4}年")
                && askedDates.end().equals(day.date())
                && actEnd.equals(LocalDate.of(expEnd.getYear(), 12, 31));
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

    private static @Nullable String resolveCutoff(
            TimePhrases.@Nullable Range phraseRange,
            @Nullable Dates dates,
            @Nullable QuestionFrame prev,
            boolean followUp,
            boolean mentionedTime) {
        if (dates == null) {
            return null;
        }
        if (phraseRange != null && dates.equals(phraseRange.dates())) {
            return phraseRange.cutoffPeriod();
        }
        return followUp && prev != null && !mentionedTime && dates.equals(prev.dates())
                ? prev.extra().cutoffPeriod()
                : null;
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
