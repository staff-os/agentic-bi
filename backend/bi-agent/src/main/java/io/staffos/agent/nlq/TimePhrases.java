package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.TimeSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Recognizes Chinese time phrases: ranges, trend grains and comparisons. */
final class TimePhrases {
    private static final Vocabulary LEXICON = Vocabulary.of("routing");

    /**
     * A recognized range: a relative name, days, or neither when the words name a time that cannot be
     * queried.
     *
     * @param label the matched words
     * @param cutoffPeriod 截至指定日期前的自然周期，仅用于判断环比单位，不写入绝对日期查询
     */
    record Range(
            @Nullable String relative,
            @Nullable Integer n,
            @Nullable Dates dates,
            String label,
            @Nullable String cutoffPeriod) {
        Range(@Nullable String relative, @Nullable Integer n, @Nullable Dates dates, String label) {
            this(relative, n, dates, label, null);
        }

        static @Nullable Range of(QuestionFrame f) {
            return f.range() == null && f.dates() == null
                    ? null
                    : new Range(f.range(), f.n(), f.dates(), "", f.extra().cutoffPeriod());
        }

        boolean known() {
            return relative != null || dates != null;
        }

        boolean samePeriod(Range other) {
            return Objects.equals(relative, other.relative)
                    && Objects.equals(n, other.n)
                    && Objects.equals(dates, other.dates);
        }
    }

    private static final List<Map.Entry<String, String>> FIXED =
            List.of(
                    Map.entry("上一周", "last_week"),
                    Map.entry("上一个月", "last_month"),
                    Map.entry("上一季度", "last_quarter"),
                    Map.entry("上一个季度", "last_quarter"),
                    Map.entry("本年", "ytd"),
                    Map.entry("上周", "last_week"),
                    Map.entry("上星期", "last_week"),
                    Map.entry("上个星期", "last_week"),
                    Map.entry("上礼拜", "last_week"),
                    Map.entry("上个礼拜", "last_week"),
                    Map.entry("本星期", "this_week"),
                    Map.entry("这星期", "this_week"),
                    Map.entry("这个星期", "this_week"),
                    Map.entry("这个季度", "this_quarter"),
                    Map.entry("本周", "this_week"),
                    Map.entry("这周", "this_week"),
                    Map.entry("上个月", "last_month"),
                    Map.entry("上月", "last_month"),
                    Map.entry("本月", "this_month"),
                    Map.entry("这个月", "this_month"),
                    Map.entry("上季度", "last_quarter"),
                    Map.entry("上个季度", "last_quarter"),
                    Map.entry("本季度", "this_quarter"),
                    Map.entry("去年", "last_year"),
                    Map.entry("今年", "ytd"),
                    Map.entry("年初至今", "ytd"),
                    Map.entry("昨天", "yesterday"),
                    Map.entry("昨日", "yesterday"),
                    Map.entry("今天", "today"),
                    Map.entry("今日", "today"));
    private static final Pattern LAST_N =
            Pattern.compile(
                    "(?:近|最近|过去)\\s*(?:([0-9]+|[一二两三四五六七八九十]+)\\s*(天|日|周|个?星期|个?月|个?季度|年)|(半年|半个月))");

    /** The period a figure is compared with, which is not the period asked for. */
    private static final String REFERENCE = "(?:上上?个?(?:周|星期|礼拜|月|季度)|前一天|前天|前一周|昨[天日]|去年)";

    private static final Pattern COMPARED_WITH =
            Pattern.compile(
                    "(?:[和与跟同比较]|相比)?(?:去年|上年)同期|(?<!占)(?:比|较)于?"
                            + REFERENCE
                            + "|[和与跟同]"
                            + REFERENCE
                            + "(?=相?比|对比|比较|相较)");

    private static final String AGAINST =
            LEXICON.expand("(?:[比较]于?|{{time.comparator}}|[vV][sS])\\s*");

    private static final Pattern NAMED_SHIFT = Pattern.compile("(?<![每各按])([日周月])环比");
    private static final Map<String, String> SHIFTS = Map.of("日", "dod", "周", "wow", "月", "mom");

    private static final String CHANGED =
            LEXICON.expand("(?:(?:涨|跌|降|增长)了?(?:多少|几)|(?:{{time.direction}})了(?:吗|没有?))");

    /** 截止日由提问指定，不能假定数据源一定晚一天更新。 */
    private static final Pattern SO_FAR = Pattern.compile("截[至止]到?(?:昨[天日]|今[天日])");

    /** 「本季度趋势」 is a trend within one quarter, not a quarterly one. */
    private static final Pattern QUARTERLY =
            Pattern.compile(
                    "[每各]一?个?季度?|[按分]季度?|逐季|哪一?个?季度|哪几个季度|(?<![上本这个一二三四两几前去0-9Qq])季度(?![初末底])");

    private TimePhrases() {}

    /** The first period asked for that can be queried. */
    static @Nullable Range range(String q, Day today) {
        return ranges(q, today).stream().filter(Range::known).findFirst().orElse(null);
    }

    /** Every period asked for, in the order of the sentence. */
    private static List<Range> ranges(String q, Day today) {
        // 「比上周」「和去年同期比」说的是对比对象，只有没说其他时间时才当作时间范围。
        List<Range> own = List.copyOf(named(withoutReference(q, today), today).values());
        var cutoff = SO_FAR.matcher(q);
        if (own.size() == 1 && cutoff.find()) {
            return List.of(through(own.getFirst(), cutoff.group(), today.date()));
        }
        return own.isEmpty()
                ? List.copyOf(named(q.replaceAll("(去年|上年)同期|[比较]于?去年", " "), today).values())
                : own;
    }

    /** 对正在进行的自然周期截到指定日期，月初等空区间必须澄清。 */
    private static Range through(Range range, String word, java.time.LocalDate today) {
        String period = range.relative();
        Dates dates = range.dates();
        // 具名月份已经解析为绝对日期。只对当月应用截止日，保留单日和显式起止日期。
        if (dates != null
                && dates.start().equals(today.withDayOfMonth(1))
                && dates.end().equals(today)
                && range.label().matches(".*月份?|20[0-9]{2}[-/.][0-9]{1,2}")) {
            period = "this_month";
        }
        var start =
                switch (String.valueOf(period)) {
                    case "this_week" -> today.with(java.time.DayOfWeek.MONDAY);
                    case "this_month" -> today.withDayOfMonth(1);
                    case "this_quarter" ->
                            today.withDayOfMonth(1).minusMonths((today.getMonthValue() - 1) % 3);
                    case "ytd" -> today.withDayOfYear(1);
                    default -> null;
                };
        if (start == null) {
            return range;
        }
        if (word.contains("今")) {
            return dates == null ? range : new Range(null, null, dates, range.label(), period);
        }
        if (start.equals(today)) {
            return new Range(null, null, null, word);
        }
        return new Range(null, null, new Dates(start, today.minusDays(1)), range.label(), period);
    }

    private static String withoutReference(String q, Day today) {
        String rest = blanked(COMPARED_WITH, q);
        String open = blanked(SO_FAR, rest);
        return named(open, today).isEmpty() ? rest : open;
    }

    /**
     * 11月比10月 asks for November against the month before. The text with such a reference replaced by
     * 环比 or 同比, as long as the text.
     */
    static String compared(String q, Day today) {
        Map<Integer, Range> found = named(q, today);
        for (Map.Entry<Integer, Range> e : found.entrySet()) {
            int at = e.getKey();
            Dates then = e.getValue().dates();
            String before = q.substring(0, at).stripTrailing();
            if (then == null || !before.matches(".*[比较]于?")) {
                continue;
            }
            int from = before.length() - (before.endsWith("于") ? 2 : 1);
            for (Range asked : found.values()) {
                Dates now = asked.dates();
                String previous = now == null ? null : now.previous(today.date());
                for (String c : previous == null ? List.of("yoy") : List.of(previous, "yoy")) {
                    if (now != null && now.shifted(c).sameDays(then)) {
                        int end = at + e.getValue().label().length();
                        String word = c.equals("yoy") ? "同比" : "环比";
                        return q.substring(0, from)
                                + word
                                + " ".repeat(end - from - 2)
                                + q.substring(end);
                    }
                }
            }
        }
        return q;
    }

    private static String blanked(Pattern p, String q) {
        return p.matcher(q).replaceAll(m -> " ".repeat(m.group().length()));
    }

    /** The text with every time phrase replaced by spaces. */
    static String without(String q, Day today) {
        StringBuilder rest =
                new StringBuilder(
                        blanked(
                                SO_FAR,
                                blanked(COMPARED_WITH, HolidayPhrases.kind(q, today).rest())));
        named(rest.toString(), today).forEach((at, r) -> blank(rest, at, at + r.label().length()));
        return rest.toString();
    }

    private static Map<Integer, Range> named(String q, Day today) {
        Map<Integer, Range> found = new TreeMap<>();
        StringBuilder rest = new StringBuilder(q);
        // 近几个工作日尚不能按自然日计算。把数量和日期类型一起交给用户改选。
        Matcher days = TimeChoice.RECENT_DAYS.matcher(q);
        while (days.find()) {
            found.put(days.start(), new Range(null, null, null, days.group()));
            blank(rest, days.start(), days.end());
        }
        Matcher m = LAST_N.matcher(rest.toString());
        while (m.find()) {
            found.put(m.start(), lastN(m));
            blank(rest, m.start(), m.end());
        }
        for (CalendarPhrases.Found f : CalendarPhrases.find(rest.toString(), today)) {
            found.put(f.at(), new Range(null, null, f.dates(), f.text()));
            blank(rest, f.at(), f.at() + f.text().length());
        }
        for (Map.Entry<String, String> e : FIXED) {
            for (int i = rest.indexOf(e.getKey()); i >= 0; i = rest.indexOf(e.getKey())) {
                found.put(i, new Range(e.getValue(), null, null, e.getKey()));
                blank(rest, i, i + e.getKey().length());
            }
        }
        // 「今年上季度」只是一个时间。
        for (int at : List.copyOf(found.keySet())) {
            Range inner = found.get(at + 2);
            if (inner != null && found.get(at).label().equals("今年")) {
                found.remove(at + 2);
                found.put(
                        at,
                        new Range(
                                inner.relative(), inner.n(), inner.dates(), "今年" + inner.label()));
            }
        }
        return found;
    }

    private static void blank(StringBuilder s, int from, int to) {
        s.replace(from, to, " ".repeat(to - from));
    }

    private static Range lastN(Matcher m) {
        if (m.group(3) != null) {
            return m.group(3).equals("半年")
                    ? new Range("last_n_months", 6, null, m.group())
                    : new Range("last_n_days", 15, null, m.group());
        }
        int n = number(m.group(1));
        String unit = m.group(2);
        if (unit.contains("天") || unit.contains("日")) {
            return new Range("last_n_days", n, null, m.group());
        }
        if (unit.contains("季度")) {
            return new Range("last_n_months", 3 * n, null, m.group());
        }
        if (unit.contains("年")) {
            return new Range("last_n_months", 12 * n, null, m.group());
        }
        return new Range(unit.contains("月") ? "last_n_months" : "last_n_weeks", n, null, m.group());
    }

    /** A period in the question that cannot be told or has no data yet, or null. */
    static @Nullable String unsupported(String q, Day today) {
        return ranges(q, today).stream()
                .filter(r -> !r.known())
                .map(Range::label)
                .findFirst()
                .orElse(null);
    }

    /** The words that ask to compare with the period before, when the engine has no such period. */
    static @Nullable String unsupportedCompare(String q, @Nullable Range range, Day today) {
        if (range == null || compare(q, range, today) != null || !comparing(q)) {
            return null;
        }
        Matcher m = Pattern.compile("环比|[比较]于?" + REFERENCE + "|" + CHANGED).matcher(q);
        return m.find() ? m.group() : null;
    }

    /** Periods to offer in place of an unsupported one, nearest first. */
    static List<String> instead(String phrase) {
        if (phrase.startsWith("上上")) {
            return phrase.contains("月")
                    ? List.of("上个月", "近2个月")
                    : phrase.contains("季") ? List.of("上季度", "近6个月") : List.of("上周", "近2周");
        }
        if (phrase.matches("(?:[上本这每各]个?)?(周|星期|礼拜).*")) {
            return List.of(phrase.startsWith("上") ? "上周每天" : "本周每天", "近7天");
        }
        if (phrase.endsWith("前天")) {
            return List.of("昨天", "近7天每天");
        }
        if (phrase.matches("(最?近|前|这).*[天日周期]")) {
            return List.of("近7天", "近2周", "近30天");
        }
        return phrase.matches(".*[日号]")
                ? List.of("近7天", "近30天", "本月", "上个月")
                : List.of("本月", "上个月", "本季度", "今年");
    }

    /**
     * The question once for each period when it names several; empty when it names one or none.
     *
     * @param plain the question with names blanked out, as long as the question
     */
    static List<String> oneRangeEach(String plain, String q, Day today) {
        List<Range> all = ranges(plain, today);
        if (all.stream().allMatch(r -> r.samePeriod(all.getFirst()))) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Range keep : all) {
            // 「超过上上周」「比9月」说的是对比对象，单独看没有意义。
            if (Pattern.compile(AGAINST + Pattern.quote(keep.label())).matcher(q).find()) {
                continue;
            }
            String one = q;
            for (Range other : all) {
                if (!other.label().equals(keep.label())) {
                    String word = Pattern.quote(other.label());
                    String link = "(?:[和与及跟同到至、从自]|截[至止]到?|" + AGAINST + ")";
                    one = one.replaceFirst(link + word + "|" + word + link + "?", "");
                }
            }
            if (!out.contains(one)) {
                out.add(one);
            }
        }
        return out;
    }

    /** 独立日期前紧贴业务名称时，删除日期会截断原名，还可能误删相邻的连接词。 */
    static boolean dayInsideName(String plain, Day today) {
        for (var range : ranges(plain, today)) {
            String label = range.label();
            if (!label.matches("[0-9一二两三四五六七八九十]{1,3}号")) {
                continue;
            }
            int at = plain.indexOf(label);
            if (at > 0) {
                String prefix = without(plain.substring(0, at), today);
                if (Leftover.words(prefix).stream()
                        .anyMatch(w -> w.at() + w.text().length() == prefix.length())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 已匹配的完整业务维度优先于其中的日历字。隐藏词段保持原位置，不影响后面的显式粒度。 */
    static @Nullable String grain(
            String text,
            @Nullable Range range,
            List<io.staffos.semantic.service.SemanticSearch.Hit> hits) {
        String masked = text;
        for (var hit : hits) {
            String name = hit.matchedText();
            if (hit.kind() == io.staffos.semantic.service.SemanticSearch.Kind.DIMENSION
                    && name.length() > 1
                    && name.matches(LEXICON.expand("^(?:{{time.unit}}).+"))) {
                masked = masked.replace(name, " ".repeat(name.length()));
            }
        }
        return grain(masked, range);
    }

    static @Nullable String grain(String q, @Nullable Range range) {
        if (q.matches(LEXICON.expand(".*({{time.grain}}|哪一?天|哪几天).*"))) {
            return "day";
        }
        if (q.matches(".*([每各]个?周|[每各]个?星期|按周|周趋势|逐周|哪一?周|哪几周).*")) {
            return "week";
        }
        if (q.matches(".*([每各]个?月|按月|月趋势|逐月|月度|哪一?个?月|哪几个月).*")) {
            return "month";
        }
        if (QUARTERLY.matcher(q).find()) {
            return "quarter";
        }
        if (q.matches(".*(趋势|走势|变化曲线).*")) {
            Dates dates = range == null ? null : range.dates();
            if (dates != null) {
                return dates.grain();
            }
            String relative = range == null || range.relative() == null ? "" : range.relative();
            // 单月趋势按天展示，避免整条曲线只有一个月度点。用户指明的粒度已在上面优先处理。
            if ("last_n_months".equals(relative)
                    && range != null
                    && Integer.valueOf(1).equals(range.n())) {
                return "day";
            }
            return relative.endsWith("months")
                    ? "month"
                    : relative.endsWith("days") ? "day" : "week";
        }
        return null;
    }

    /** The comparison asked for; null when there is none or the engine has none for the period. */
    static @Nullable String compare(String q, @Nullable Range range, Day today) {
        if (q.contains("同比") || q.matches(".*((去年|上年)同期|[比较]于?去年|[和与跟同]去年(相?比|对比|比较)).*")) {
            return "yoy";
        }
        if (!comparing(q)) {
            return null;
        }
        // 先去掉日期，避免把「到14日环比」「近30日环比」的末字当作显式比较单位。
        if (q.contains("环比")) {
            Matcher shift = NAMED_SHIFT.matcher(without(q, today));
            if (shift.find()) {
                return SHIFTS.get(shift.group(1));
            }
        }
        return previous(range, today);
    }

    /** 只说环比还不能确定以日、周还是月为单位；带日期的沿用该区间的规则。 */
    static boolean needsCompareUnit(String plain) {
        return plain.contains("环比")
                && !plain.contains("不看环比")
                && !NAMED_SHIFT.matcher(plain).find();
    }

    private static boolean comparing(String q) {
        return q.contains("环比")
                || COMPARED_WITH.matcher(q).find()
                || Pattern.compile(CHANGED).matcher(q).find();
    }

    /** 近 N 天、周、月: several periods in a row, so shifting them by one overlaps with themselves. */
    static boolean rolling(@Nullable String relative, @Nullable Integer n) {
        return relative != null && relative.startsWith("last_n_") && n != null && n > 1;
    }

    /** The comparison with the period just before; null when the engine has none. */
    static @Nullable String previous(@Nullable Range range, Day today) {
        if (range == null) {
            return "wow";
        }
        Dates dates = range.dates();
        if (dates != null && range.cutoffPeriod() == null) {
            return dates.previous(today.date());
        }
        return relativePrevious(
                range.cutoffPeriod() != null ? range.cutoffPeriod() : range.relative(), range.n());
    }

    static @Nullable String relativePrevious(@Nullable String relative, @Nullable Integer n) {
        if (rolling(relative, n)) {
            return TimeSpec.POP;
        }
        String r = String.valueOf(relative);
        if (r.contains("month")) {
            return "mom";
        }
        if (r.equals("yesterday") || r.equals("today") || r.equals("last_n_days")) {
            return "dod";
        }
        return r.contains("week") ? "wow" : null;
    }

    static int number(String s) {
        if (s.chars().allMatch(Character::isDigit)) {
            return Integer.parseInt(s);
        }
        String digits = "零一二三四五六七八九";
        if (s.equals("两")) {
            return 2;
        }
        if (s.equals("十")) {
            return 10;
        }
        if (s.startsWith("十")) {
            return 10 + digits.indexOf(s.charAt(1));
        }
        if (s.endsWith("十")) {
            return digits.indexOf(s.charAt(0)) * 10;
        }
        if (s.length() == 3 && s.charAt(1) == '十') {
            return digits.indexOf(s.charAt(0)) * 10 + digits.indexOf(s.charAt(2));
        }
        return Math.max(1, digits.indexOf(s.charAt(0)));
    }
}
