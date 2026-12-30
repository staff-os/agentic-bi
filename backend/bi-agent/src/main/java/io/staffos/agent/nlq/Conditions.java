package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Exclusions (除了华东) and metric limits (超过100万) in a question.
 *
 * @param excluded dimension key to the values left out
 * @param thresholds limits on metrics
 * @param unclear a limit that is there but cannot be told, e.g. 100万左右 or 环比波动超过10%
 * @param instead what the unclear limit should say to be understood; null when there is nothing
 * @param limit the first limit's words; null when there is none
 * @param rank a ranking by change, e.g. 环比下降最多; null when there is none
 * @param measure {@link QuestionFrame#AMOUNT} for 按变化量, {@link Threshold#CHANGE} for 按变化率
 * @param rest the question with these conditions blanked out, as long as the question
 */
record Conditions(
        Map<String, List<String>> excluded,
        List<Threshold> thresholds,
        @Nullable String unclear,
        @Nullable String instead,
        @Nullable String limit,
        Limits.@Nullable Rank rank,
        @Nullable String measure,
        String rest) {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final String EXCLUDE =
            LEXICON.expand(
                    "(?:除了?|{{conditions.exclude}}|(?<!要)不要|(?<!看)不看|(?<!是)不是|(?<!有)没有|排除掉?|剔除掉?|扣除|去掉|去除|非)");
    private static final String AND = "\\s*[、和与及跟]?\\s*";

    /**
     * @param timeless the question with its time phrases blanked out
     * @param metrics the metrics asked for, or the previous answer's for a follow-up
     * @param calc share, daily or ratio when the question asks for it
     * @param ratio the division the question asks for, or null
     */
    static Conditions read(
            String question,
            String timeless,
            List<Hit> hits,
            List<String> metrics,
            @Nullable String calc,
            @Nullable Ratio ratio,
            SemanticModel model,
            Scope scope) {
        StringBuilder rest = new StringBuilder(timeless);
        Map<String, List<String>> excluded = exclusions(hits, rest);
        Limits limits = new Limits(question, rest, hits, metrics, calc, ratio, model, scope).read();
        return new Conditions(
                excluded,
                limits.thresholds(),
                limits.unclear(),
                limits.instead(),
                limits.first(),
                limits.rank(),
                limits.measure(),
                rest.toString());
    }

    /** What the ranking goes by, as in {@link QuestionFrame#by()}; null unless it is a change. */
    @Nullable String rankedBy() {
        if (rank == null) {
            return null;
        }
        // 比率的变化只有百分点一种说法。
        boolean amount =
                QuestionFrame.AMOUNT.equals(measure) && Threshold.CHANGE.equals(rank.kind());
        return amount ? QuestionFrame.AMOUNT : rank.kind();
    }

    /** Whether a limit or ranking needs a period to compare with. */
    boolean ofChange() {
        return rank != null || thresholds.stream().anyMatch(Threshold::ofChange);
    }

    // ------------------------------------------------------------------ exclusions

    private static Map<String, List<String>> exclusions(List<Hit> hits, StringBuilder rest) {
        List<Hit> values = hits.stream().filter(h -> h.kind() == Kind.DIMENSION_VALUE).toList();
        if (values.isEmpty()) {
            return Map.of();
        }
        String one = words(values.stream().map(Hit::matchedText));
        Stream<String> names =
                hits.stream().filter(h -> h.kind() == Kind.DIMENSION).map(Hit::matchedText);
        String item = one + words(Stream.concat(names, values.stream().map(Hit::name))) + "?";
        String list = "(" + item + "(?:" + AND + item + ")*)(?!\\s*(?:筛选|条件|限制))";
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (String form :
                List.of(
                        EXCLUDE + "\\s*" + list + "(?:以外|之外|外)?",
                        list + LEXICON.expand("\\s*(?:{{conditions.beyond}})"))) {
            Matcher m = Pattern.compile(form, Pattern.CASE_INSENSITIVE).matcher(rest.toString());
            while (m.find()) {
                String span = m.group(1).toLowerCase(Locale.ROOT);
                for (Hit h : values) {
                    if (span.contains(h.matchedText().toLowerCase(Locale.ROOT))) {
                        List<String> of = out.computeIfAbsent(h.key(), k -> new ArrayList<>());
                        if (!of.contains(h.value())) {
                            of.add(h.value());
                        }
                    }
                }
                blank(rest, m.start(), m.end());
            }
        }
        return out;
    }

    private static String words(Stream<String> texts) {
        return texts.distinct()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .map(Pattern::quote)
                .collect(Collectors.joining("|", "(?:", ")"));
    }

    static void blank(StringBuilder s, int from, int to) {
        s.replace(from, to, " ".repeat(to - from));
    }
}
