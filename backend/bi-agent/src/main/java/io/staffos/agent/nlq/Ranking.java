package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The ranking a question asks for: 前10, 最高的3个.
 *
 * @param top how many are kept; null when no number is said
 * @param at where its words start; -1 when there are none
 */
record Ranking(@Nullable Integer top, boolean ascending, int at) {
    private static final Vocabulary LEXICON = Vocabulary.of("requirements");

    /** How many are kept when the question only says 最高. */
    static final int DEFAULT = 10;

    private static final Pattern TOP =
            Pattern.compile(
                    "(?:前|top|TOP|Top)\\s*([0-9]+|[一二两三四五六七八九十]+)(?![0-9一二两三四五六七八九十天日周年%％]|个?月|个?星期)");
    private static final Pattern TRAILING_TAKE =
            Pattern.compile("[，,]?(?:仅|只)?" + Vocabulary.of("request").rx("group.return") + "$");
    private static final Pattern BOTTOM =
            Pattern.compile(
                    "(?:后|倒数)\\s*([0-9]+|[一二两三四五六七八九十]+)(?![0-9一二两三四五六七八九十天日周年.%％]|个?月|个?星期)");
    private static final Pattern MOST =
            Pattern.compile(
                    "最([高多大好长低少小差短])的?\\s*(?:([0-9]+|[一二两三四五六七八九十]+)\\s*[个名家位条种款类座台辆所只支张笔单项]?(?!\\s*[0-9天日周月年季]))?");
    private static final Pattern FIRST = Pattern.compile("(?:排名?|排行)?第一名?(?![个次周季月天步])");

    private static final Pattern HIGH = Pattern.compile("最[高多大好长]|排名|排行");
    private static final Pattern LOW = Pattern.compile("最[低少小差短]");

    private static final List<Pattern> PATTERNS = List.of(TOP, BOTTOM, MOST, FIRST);

    /** 「下降最多的十个」里的「最多」说的是降幅，方向和默认条数以变化为准。 */
    Ranking by(Limits.@Nullable Rank change) {
        if (change == null) {
            return this;
        }
        Integer asked = change.count() == null ? top : change.count();
        return new Ranking(
                java.util.Objects.requireNonNullElse(asked, DEFAULT),
                change.ascending(),
                change.at());
    }

    /** Whether a text ranks something. */
    static boolean in(String text) {
        return of(text).at() >= 0;
    }

    /** Reads the ranking out of a question without its time phrases. */
    static Ranking of(String text) {
        String q = text.toLowerCase(Locale.ROOT);
        Matcher t = TOP.matcher(q);
        if (t.find()) {
            var before = q.substring(0, t.start());
            var ascending = SpokenOrder.direction(TRAILING_TAKE.matcher(before).replaceFirst(""));
            return new Ranking(
                    TimePhrases.number(t.group(1)), Boolean.TRUE.equals(ascending), t.start());
        }
        Matcher b = BOTTOM.matcher(q);
        if (b.find()) {
            return new Ranking(TimePhrases.number(b.group(1)), true, b.start());
        }
        Matcher most = MOST.matcher(q);
        if (most.find()) {
            if (most.group(2) == null
                    && (FIRST.matcher(q).find()
                            || q.matches(LEXICON.expand(".*哪一?[个位家条种类座处](?!季度|{{rank.period}}).*"))
                                    && !q.matches(LEXICON.expand(".*(?:{{rank.modifier}}).*")))) {
                return new Ranking(1, "低少小差短".contains(most.group(1)), most.start());
            }
            return most.group(2) == null
                    ? new Ranking(null, false, most.start())
                    : new Ranking(
                            TimePhrases.number(most.group(2)),
                            "低少小差短".contains(most.group(1)),
                            most.start());
        }
        Matcher first = FIRST.matcher(q);
        return first.find() ? new Ranking(1, false, first.start()) : new Ranking(null, false, -1);
    }

    /** Which end a question without a number asks for, {@link Extra#HIGHEST} or {@link Extra#LOWEST}; null for neither. */
    static @Nullable String end(String text) {
        return HIGH.matcher(text).find()
                ? Extra.HIGHEST
                : LOW.matcher(text).find() ? Extra.LOWEST : null;
    }

    /** 是否说了从哪一头取，只说「前2名」时为 false。 */
    static boolean directed(String text) {
        return end(text) != null
                || BOTTOM.matcher(text).find()
                || SpokenOrder.direction(text) != null;
    }

    /** The text with 前三名 and the like replaced by spaces. */
    static String unranked(String text) {
        String s = text;
        for (Pattern p : PATTERNS) {
            s = p.matcher(s).replaceAll(m -> " ".repeat(m.group().length()));
        }
        return s;
    }

    /** The metric named just before a ranking first, as results are ordered by the first one. */
    static List<String> first(Set<String> metrics, List<Hit> hits, String q, int at) {
        if (at < 0) {
            return List.copyOf(metrics);
        }
        List<String> out = new ArrayList<>(metrics);
        hits.stream()
                .filter(h -> h.kind() == SemanticSearch.Kind.METRIC)
                .filter(h -> q.lastIndexOf(h.matchedText().toLowerCase(Locale.ROOT), at) >= 0)
                .max(
                        java.util.Comparator.comparingInt(
                                h -> q.lastIndexOf(h.matchedText().toLowerCase(Locale.ROOT), at)))
                .ifPresent(h -> {
                    out.remove(h.key());
                    out.addFirst(h.key());
                });
        return List.copyOf(out);
    }
}
