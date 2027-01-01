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
                    "last_n_months",
                    "last_n_quarters",
                    "last_n_years");
    private static final Set<String> GRAINS = Set.of("day", "week", "month", "quarter", "year");
    private static final Set<String> COMPARES = Set.of("dod", "wow", "mom", "yoy", "pop");
    private static final Set<String> DAY_KINDS = Set.of("workday", "offday", "weekend", "holiday");
    private static final Pattern ISO_OR_YEAR =
            Pattern.compile("(?i)(?:20[0-9]{2}(?:[-/年.]|[0-9]{0,2})|[0-9]{1,2}月[0-9]{0,2}[日号]?)");
    private static final Vocabulary TIME_WORDS = Vocabulary.of("time");
    private static final Pattern PERIOD_CUE =
            LanguageWindow.words(
                    TIME_WORDS.rxGroup("period") + "|" + TIME_WORDS.rxGroup("rolling"));
    private static final Pattern GRAIN_WORD =
            Pattern.compile("(?iu)" + TIME_WORDS.rxGroup("grain"));
    private static final Pattern COMPARE_WORD =
            Pattern.compile("(?iu)" + TIME_WORDS.rxGroup("compare"));
    private static final Pattern TREND_CUE = Pattern.compile("(?iu)趋势|走势|曲线|trend|over\\s+time");
    private static final Pattern MONTH_CUE = monthCuePattern();
    private static final Pattern DROP_GRAIN =
            Pattern.compile("(?:去掉|取消|不看|不按)[^，,。；;]{0,6}(?:趋势|走势|分期|[日天周月季年])");
    private static final Pattern DROP_COMPARE =
            Pattern.compile("(?:去掉|取消|不看|不要)[^，,。；;]{0,6}(?:同期|同比|环比|对比)");
    private static final Pattern EN_WORKDAY = Pattern.compile("(?i)\\b(?:workday|weekday)s?\\b");
    private static final Pattern EN_OFFDAY = Pattern.compile("(?i)\\b(?:weekend|offday)s?\\b");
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
        TimePhrases.Range askedRange = TimePhrases.range(question, day);
        if (askedRange == null && hasNonPhraseTimeCue(question)) {
            var term = PERIOD_CUE.matcher(question);
            var range = term.find() ? LanguageWindow.relative(term.group(), day.date()) : null;
            if (range == null
                    || term.find()
                    || ISO_OR_YEAR.matcher(question).find()
                    || MONTH_CUE.matcher(question).find()) {
                throw new VerificationException("无法确认唯一的时间范围");
            }
            askedRange = new TimePhrases.Range(range.relative(), range.n(), Dates.of(range), "");
        }
        boolean mentionedTime = askedRange != null;
        QuestionFrame prev = turn.previous();
        TimeRangeValues range =
                time == null
                        ? handleOmittedRange(prev, followUp, mentionedTime, true)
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
        String days = resolveDays(question, day, time == null ? null : time.days(), prev, followUp);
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
        TimePhrases.Range effectiveRange = effectiveRange(askedRange, prev, followUp);
        String expected = dropped ? null : explicitCompare(question, effectiveRange, day);
        boolean hasWord = !dropped && (expected != null || COMPARE_WORD.matcher(question).find());
        if (compare == null) {
            return handleOmittedCompare(expected, hasWord, dropped, followUp, prev);
        }
        if (dropped) {
            throw new VerificationException("原问题已取消同期对比，请省略 time.compare");
        }
        if (followUp && prev != null && compare.equals(prev.compare()) && expected == null) {
            return compare;
        }
        if (!hasWord) {
            throw new VerificationException("原问题未要求同期对比，请省略 time.compare");
        }
        if (expected != null && !expected.equals(compare)) {
            throw new VerificationException(
                    "time.compare(" + compare + ") 与原问题要求的对比方式(" + expected + ")不一致");
        }
        return compare;
    }

    private static @Nullable String handleOmittedCompare(
            @Nullable String expected,
            boolean hasWord,
            boolean dropped,
            boolean followUp,
            @Nullable QuestionFrame prev) {
        String prevCompare = !dropped && followUp && prev != null ? prev.compare() : null;
        if (expected != null && !expected.equals(prevCompare)) {
            throw new VerificationException("原问题明确要求 " + expected + " 同期对比，请提供 time.compare");
        }
        if (hasWord && prevCompare == null) {
            throw new VerificationException("原问题明确要求同期对比，请提供 time.compare");
        }
        return prevCompare;
    }

    private static TimePhrases.@Nullable Range effectiveRange(
            TimePhrases.@Nullable Range askedRange,
            @Nullable QuestionFrame prev,
            boolean followUp) {
        if (askedRange != null) {
            return askedRange;
        }
        return followUp && prev != null ? TimePhrases.Range.of(prev) : null;
    }

    private static @Nullable String explicitCompare(
            String question, TimePhrases.@Nullable Range effectiveRange, Day day) {
        String asked = TimePhrases.compare(question, effectiveRange, day);
        if (asked != null) {
            return asked;
        }
        var matcher = COMPARE_WORD.matcher(question);
        if (!matcher.find()) {
            return null;
        }
        String meaning = TIME_WORDS.meaning("compare", matcher.group());
        return COMPARES.contains(meaning) ? meaning : null;
    }

    private static @Nullable String resolveDays(
            String question,
            Day day,
            @Nullable String rawDays,
            @Nullable QuestionFrame prev,
            boolean followUp) {
        String days = validatedEnum(rawDays, DAY_KINDS, "不支持的日历类型: ");
        boolean everyDay = HolidayPhrases.EVERY_DAY.matcher(question).find();
        String asked = everyDay ? null : askedDayKind(question, day);
        if (days == null) {
            String prevDays = followUp && prev != null && !everyDay ? prev.extra().days() : null;
            if (asked != null && !asked.equals(prevDays)) {
                throw new VerificationException("原问题明确要求按 " + asked + " 日历口径统计，请提供 time.days");
            }
            return prevDays;
        }
        if (everyDay) {
            throw new VerificationException("原问题已取消日历类型限制，请省略 time.days");
        }
        if (asked != null && !asked.equals(days)) {
            throw new VerificationException(
                    "time.days(" + days + ") 与原问题要求的日历口径(" + asked + ")不一致");
        }
        if (asked == null && (!followUp || prev == null || !days.equals(prev.extra().days()))) {
            throw new VerificationException("原问题未指定日历类型 " + days + "，请省略 time.days");
        }
        return days;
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

    private static @Nullable String askedDayKind(String question, Day day) {
        String parsed = HolidayPhrases.kind(question, day).kind();
        if (parsed != null) {
            return parsed;
        }
        if (question.contains("工作日") || EN_WORKDAY.matcher(question).find()) {
            return TimeSpec.WORKDAY;
        }
        if (question.contains("休息日")
                || question.contains("非工作日")
                || EN_OFFDAY.matcher(question).find()) {
            return TimeSpec.OFFDAY;
        }
        if (question.contains("节假日")
                || question.contains("法定假日")
                || EN_HOLIDAY.matcher(question).find()) {
            return TimeSpec.HOLIDAY;
        }
        return null;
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
            return handleOmittedRange(prev, followUp, mentionedTime, false);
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
            @Nullable QuestionFrame prev,
            boolean followUp,
            boolean mentionedTime,
            boolean timeOmitted) {
        if (mentionedTime) {
            throw new VerificationException(
                    timeOmitted
                            ? "原问题明确提及了时间范围，必须提供对应的 time 字段"
                            : "原问题明确提及了时间范围，time 中必须提供 range 或 start/end");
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
        TimeResolver resolver =
                new TimeResolver(
                        Clock.fixed(
                                day.date().atStartOfDay(ZoneOffset.UTC).toInstant(),
                                ZoneOffset.UTC),
                        ZoneOffset.UTC,
                        1);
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
        if (rawRange == null) {
            return new TimeRangeValues(null, null, null);
        }
        String key = rawRange.strip().toLowerCase(Locale.ROOT);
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
                || PERIOD_CUE.matcher(question).find();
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
