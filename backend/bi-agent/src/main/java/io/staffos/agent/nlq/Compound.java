package io.staffos.agent.nlq;

import io.staffos.agent.nlq.Extra.Streak;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * 连续变化，以及用「或」连接的条件。
 *
 * @param rest 去掉连续变化后的文字，长度不变
 */
record Compound(@Nullable Streak streak, String rest) {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final String NUMBER = "([0-9]+|[一二两三四五六七八九十]+)";
    private static final String PERIOD = "\\s*(个?月|个?季度|周|个?星期|天|日)";
    private static final String MOVE = LEXICON.expand("({{change.series}})了?");
    private static final Pattern STREAK =
            Pattern.compile(
                    "(?:(?:最近|近|过去)\\s*)?连续\\s*"
                            + NUMBER
                            + PERIOD
                            + "\\s*(?:都|均|环比|在|出现|呈现?)*\\s*"
                            + MOVE
                            + "|(?:(?:最近|近|过去)\\s*)?连续\\s*"
                            + MOVE
                            + "\\s*"
                            + NUMBER
                            + PERIOD);

    private static final String FALLS = LEXICON.expand("(?s).*(?:{{sequence.falling}}).*");

    /**
     * @param plain 指标名已替换为空格的问题
     */
    static Compound read(String plain) {
        StringBuilder rest = new StringBuilder(plain);
        Streak streak = streak(rest);
        return new Compound(streak, rest.toString());
    }

    private static @Nullable Streak streak(StringBuilder rest) {
        Matcher m = STREAK.matcher(rest.toString());
        if (!m.find()) {
            return null;
        }
        // 「连续3个月下降」和「连续下降3个月」。
        boolean first = m.group(1) != null;
        String move = first ? m.group(3) : m.group(4);
        int n = TimePhrases.number(first ? m.group(1) : m.group(5));
        if (n < 2 || n > 12) {
            return null;
        }
        String unit = first ? m.group(2) : m.group(6);
        String grain =
                unit.endsWith("月")
                        ? "month"
                        : unit.endsWith("季度") ? "quarter" : unit.matches("天|日") ? "day" : "week";
        Conditions.blank(rest, m.start(), m.end());
        return new Streak(n, move.matches(FALLS), grain);
    }

    /** 连续 N 期变化要比较最近 N+1 个完整周期。 */
    static Dates periods(Streak s, LocalDate today) {
        LocalDate next =
                switch (s.grain()) {
                    case "day" -> today;
                    case "week" -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                    case "month" -> today.withDayOfMonth(1);
                    default ->
                            today.withDayOfMonth(1)
                                    .withMonth((today.getMonthValue() - 1) / 3 * 3 + 1);
                };
        int n = s.n() + 1;
        LocalDate start =
                switch (s.grain()) {
                    case "day" -> next.minusDays(n);
                    case "week" -> next.minusWeeks(n);
                    case "month" -> next.minusMonths(n);
                    default -> next.minusMonths(3L * n);
                };
        return new Dates(start, next.minusDays(1));
    }

    // ------------------------------------------------------------------ 或者

    /** 「或」连接了什么。 */
    enum Or {
        /** 没有「或」，或者连接的是同一个维度的取值。 */
        NONE,
        /** 连接了两个维度的取值，满足其一即可。 */
        EITHER,
        /** 连接了还不能表达的条件。 */
        UNCLEAR
    }

    private static final Pattern OR = Pattern.compile("或者是?|或是|(?<!抑)或(?![许多以更])");

    static Or or(
            String question, Map<String, List<String>> filters, List<Hit> hits, boolean limited) {
        Matcher m = OR.matcher(question);
        boolean either = false;
        while (m.find()) {
            List<String> left = beside(question.substring(0, m.start()), hits, filters, false);
            List<String> right = beside(question.substring(m.end()), hits, filters, true);
            if (left.isEmpty() || right.isEmpty()) {
                if (limited || !left.isEmpty() || !right.isEmpty()) {
                    return Or.UNCLEAR;
                }
                continue;
            }
            if (left.stream().noneMatch(right::contains)) {
                either = true;
            }
        }
        if (!either) {
            return Or.NONE;
        }
        return filters.size() == 2 && !limited && apart(question, hits, filters)
                ? Or.EITHER
                : Or.UNCLEAR;
    }

    /** 「上海特来电或者杭州」里城市出现在两侧，不能理解为城市或运营商。 */
    private static boolean apart(
            String question, List<Hit> hits, Map<String, List<String>> filters) {
        String s = question.toLowerCase(Locale.ROOT);
        List<int[]> ranges = new ArrayList<>();
        for (String d : filters.keySet()) {
            int[] range = {Integer.MAX_VALUE, -1};
            for (Hit h : hits) {
                if (h.kind() == Kind.DIMENSION_VALUE && h.key().equals(d)) {
                    String word = h.matchedText().toLowerCase(Locale.ROOT);
                    range[0] = Math.min(range[0], s.indexOf(word));
                    range[1] = Math.max(range[1], s.lastIndexOf(word));
                }
            }
            ranges.add(range);
        }
        int[] a = ranges.getFirst();
        int[] b = ranges.getLast();
        return a[1] < b[0] || b[1] < a[0];
    }

    /** 紧挨着「或」的取值属于哪些维度。 */
    private static List<String> beside(
            String text, List<Hit> hits, Map<String, List<String>> filters, boolean after) {
        String s = text.strip().toLowerCase(Locale.ROOT);
        return hits.stream()
                .filter(h -> h.kind() == Kind.DIMENSION_VALUE && filters.containsKey(h.key()))
                .filter(h -> {
                    String word = h.matchedText().toLowerCase(Locale.ROOT);
                    return after ? s.startsWith(word) : s.endsWith(word) || s.endsWith(word + "的");
                })
                .map(Hit::key)
                .distinct()
                .toList();
    }
}
