package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.time.HolidayCalendar;
import io.staffos.query.time.HolidayText;
import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.query.time.TimeResolver;
import io.staffos.query.time.Today;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * 国庆期间 and 上个月工作日. Both need the holiday calendar an administrator imports; without the year asked
 * for the words stay unread and the user is asked for other dates.
 */
final class HolidayPhrases {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final Map<String, String> KINDS =
            Map.of(
                    "工作日", TimeSpec.WORKDAY,
                    "非工作日", TimeSpec.OFFDAY,
                    "休息日", TimeSpec.OFFDAY,
                    "法定节假日", TimeSpec.HOLIDAY,
                    "法定假日", TimeSpec.HOLIDAY);

    private static final String YEAR = "(?:(?<year>(?:20)?[0-9]{2}|去|今|本|前)年的?)?";
    private static final String PERIOD = "(?:放?假期间|期间|假期|长假|小长假|黄金周)";

    /** 元旦 on its own is January 1st, and 十一 may start 十一月; both need 期间 or the like. */
    private static final Pattern NAMED =
            Pattern.compile(
                    YEAR
                            + "(?:(?<name>国庆节?|春节|五一|劳动节|中秋节?|端午节?|清明节?)"
                            + PERIOD
                            + "?|(?<short>十一|元旦)"
                            + PERIOD
                            + LEXICON.expand(
                                    ")(?!期间|{{holiday.boundary}}|当[天日]|那天|第|[上下]半|\\s*[到至~～—–－-])"));

    /** 每个工作日、近5个工作日、第一个工作日 and 不含节假日 mean something else. */
    private static final Pattern KIND =
            Pattern.compile(
                    LEXICON.expand(
                            "(?<![非每个各第几一二两三四五六七八九十0-9]|{{holiday.exclude}}|[上下]个)的?(?<kind>法定节假日|法定假日|非工作日|休息日|工作日)(?:期间|里)?(?!\\s*(?:和|与|跟|及|或|、|{{holiday.compare}}|[0-9]|平均每))"));

    /** 取消此前只看某类日期的限制。 */
    static final Pattern EVERY_DAY =
            Pattern.compile("(?:不限|去掉|取消|不分|不看)(?:法定)?(?:非?工作日|节?假日|休息日)|整段时间|所有日期|全部日期");

    private static final List<Map.Entry<String, String>> LABELS =
            List.of(
                    Map.entry(TimeSpec.WORKDAY, "工作日"),
                    Map.entry(TimeSpec.OFFDAY, "休息日"),
                    Map.entry(TimeSpec.HOLIDAY, "法定节假日"));

    private HolidayPhrases() {}

    /**
     * What is left of a question after its kind of day.
     *
     * @param kind workday, offday or holiday; null when it names none, or several
     * @param rest the question with those words replaced by spaces
     */
    record Kind(@Nullable String kind, String rest) {}

    /** The kind of day a question is limited to, when a calendar tells which days those are. */
    static Kind kind(String q, Day today) {
        if (today.holidays().years().isEmpty()) {
            return new Kind(null, q);
        }
        return requested(q);
    }

    /** 提取原话的日历要求。真正执行时仍须校验租户日历是否可用。 */
    static Kind requested(String q) {
        Matcher every = EVERY_DAY.matcher(q);
        if (every.find()) {
            StringBuilder rest = new StringBuilder(q);
            Conditions.blank(rest, every.start(), every.end());
            return new Kind(null, rest.toString());
        }
        Matcher m = KIND.matcher(q);
        if (!m.find()) {
            return new Kind(null, q);
        }
        StringBuilder rest = new StringBuilder(q);
        Conditions.blank(rest, m.start(), m.end());
        String kind = KINDS.get(m.group("kind"));
        // 「工作日和休息日的GMV」要分开看，一次只能看一种。
        boolean single = !rest.toString().matches("(?s).*(?:工作日|节假日|休息日|法定假日).*");
        return single ? new Kind(kind, rest.toString()) : new Kind(null, q);
    }

    static String label(String kind) {
        return LABELS.stream()
                .filter(e -> e.getKey().equals(kind))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(kind);
    }

    /** The holiday named at a place in the text; null when there is none or its days are unknown. */
    static CalendarPhrases.@Nullable Found at(String q, int from, Day today) {
        HolidayCalendar known = today.holidays();
        if (known.years().isEmpty()) {
            return null;
        }
        Matcher m = NAMED.matcher(q).region(from, q.length()).useTransparentBounds(true);
        if (!m.lookingAt()) {
            return null;
        }
        String said = m.group("name") == null ? m.group("short") : m.group("name");
        String name = HolidayText.NAMES.get(said);
        LocalDate day = today.date();
        Integer year = year(m.group("year"), name, day, known);
        Period p = year == null || !known.has(year) ? null : known.holiday(name, year);
        if (year == null || p == null || p.start().isAfter(day)) {
            return null;
        }
        // 假期还没过完时，去年也只看同样的天数。
        LocalDate end = p.end().isAfter(day) ? day : p.end();
        Period before = known.has(year - 1) ? known.holiday(name, year - 1) : null;
        Dates lastYear = null;
        if (before != null) {
            LocalDate same = before.start().plusDays(end.toEpochDay() - p.start().toEpochDay());
            boolean whole = end.equals(p.end()) || same.isAfter(before.end());
            lastYear = new Dates(before.start(), whole ? before.end() : same);
        }
        Dates dates = new Dates(p.start(), end, new Dates.Holiday(name, year, lastYear));
        return new CalendarPhrases.Found(from, m.group(), dates);
    }

    /** The year named, or that of the latest such holiday that has begun. */
    private static @Nullable Integer year(
            @Nullable String word, String name, LocalDate today, HolidayCalendar known) {
        if (word != null) {
            return switch (word) {
                case "去" -> today.getYear() - 1;
                case "前" -> today.getYear() - 2;
                case "今", "本" -> today.getYear();
                default -> Integer.parseInt(word) % 100 + 2000;
            };
        }
        if (!known.has(today.getYear())) {
            return null;
        }
        Period now = known.holiday(name, today.getYear());
        return now != null && now.start().isAfter(today) ? today.getYear() - 1 : today.getYear();
    }

    /** Asks for something else when a year the answer needs has no calendar; null when all have. */
    static ParseOutcome.@Nullable Clarify check(
            String question, QuestionFrame f, Today today, SemanticModel model, Scope scope) {
        String kind = f.extra().days();
        Dates dates = f.dates();
        Dates.Holiday holiday = dates == null ? null : dates.holiday();
        boolean yoy = "yoy".equals(f.compare());
        if (kind != null) {
            // 只说日期类型不能确定要查哪一年的日历。追问已在合并时继承上轮范围。
            if (f.asked() == null) {
                return new ParseOutcome.Clarify(
                        "请先说明要统计哪个时间范围内的" + label(kind) + "，例如上周或本月。",
                        "revise",
                        question,
                        List.of());
            }
            HolidayCalendar known = today.holidays(scope.tenant());
            Period p = today.period(f.asked());
            Integer missing = known.missing(p);
            String compare = f.compare();
            if (missing == null && compare != null && !(yoy && holiday != null)) {
                missing = known.missing(TimeResolver.shift(p, compare));
            }
            if (missing != null) {
                return ask(
                        "还没有导入 " + missing + " 年的节假日安排，不能只看" + label(kind) + "。可以先看整段时间：",
                        question,
                        f.extended(f.extra().withDays(null)),
                        model);
            }
        }
        if (yoy && holiday != null && holiday.lastYear() == null) {
            return ask(
                    "还没有导入 "
                            + (holiday.year() - 1)
                            + " 年的节假日安排，不能和去年的"
                            + holiday.name()
                            + "对比。可以先看今年的：",
                    question,
                    f.compared(null),
                    model);
        }
        return null;
    }

    private static ParseOutcome.Clarify ask(
            String ask, String question, QuestionFrame instead, SemanticModel model) {
        String option = FrameText.standalone(instead, model);
        return new ParseOutcome.Clarify(
                ask, "replace", question, List.of(new ParseOutcome.Clarify.Option(option, option)));
    }
}
