package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * One metric divided by another in a question: 退款金额占GMV的比例, GMV除以订单数, GMV/订单数. Both are taken over
 * the same period, filters and groups; a question that wants anything else is asked about.
 *
 * @param numerator metric key
 * @param denominator metric key
 * @param part whether it is asked as a part (占), which needs the same unit
 * @param spans where the question says it, from the first metric to the last word about it
 * @param apart what only the denominator is limited to, e.g. 华东 in 除以华东GMV; null when nothing
 * @param own the values among those words, by dimension
 * @param goesOn whether the first metric is the previous answer's
 * @param ranked whether the groups are ranked by a metric rather than by the ratio
 * @param rest the question without the words of the division, as long as the question
 */
record Ratio(
        String numerator,
        String denominator,
        boolean part,
        List<Span> spans,
        @Nullable String apart,
        Map<String, List<String>> own,
        boolean goesOn,
        boolean ranked,
        String rest) {
    private static final Vocabulary LEXICON = Vocabulary.of("requirements");

    /** A part of the question. */
    record Span(int start, int end) {
        boolean holds(int at) {
            return start <= at && at < end;
        }
    }

    private static final String GAP = "(?<gap>" + Arithmetic.GAP + "{0,12}?)";
    private static final String DIVIDE = "除以|比上(?![上个]*[周月年季期次])|[/／÷]";
    private static final String PART = "占(?!比)[了据到]?";
    private static final String OF =
            "(?<tail>\\s*的?\\s*(?:(?:多少|多大)?(?:比例|比重|百分比|比率|份额)|多少|多大|几成|百分之(?:几|多少)|比(?![较上\\p{IsHan}])))?";

    /** 「除以GMV的比例」说的还是同一次相除。 */
    private static final String QUOTIENT = LEXICON.expand("(?<tail>\\s*的\\s*(?:{{ratio.name}}))?");

    private static final Pattern DIVIDED =
            Pattern.compile(
                    named("a") + "\\s*(?<op>" + DIVIDE + ")\\s*" + GAP + named("b") + QUOTIENT);

    private static final Pattern PARTS =
            Pattern.compile(named("a") + "\\s*(?<op>" + PART + ")\\s*" + GAP + named("b") + OF);
    private static final Pattern PAIR =
            Pattern.compile(
                    named("a")
                            + "\\s*(?<op>[和与跟及同])\\s*"
                            + GAP
                            + named("b")
                            + "(?<tail>\\s*(?:之[比商]|的?比值|的商(?![\\p{IsHan}&&[^是有为]])|相除))");

    /** 「各渠道GMV和订单数的比例」也可能指各自的占比，因此只在没有分组时使用。 */
    private static final Pattern PAIR_PROPORTION =
            Pattern.compile(
                    named("a")
                            + "\\s*(?<op>[和与跟及同])\\s*"
                            + GAP
                            + named("b")
                            + "(?<tail>\\s*的?比[例率])");

    private static final Pattern GOES_ON =
            Pattern.compile(
                    "^\\s*(?:那么?|再|然后)?\\s*(?<a>)(?<op>"
                            + DIVIDE
                            + "|"
                            + PART
                            + ")\\s*"
                            + GAP
                            + named("b")
                            + OF
                            + "\\s*(?:呢|是多少|多少)?[？?]?\\s*$");

    private static final String SIGN = "[×*＊÷/／+＋\\-−－]";

    /** 前后还有其他运算或并列的指标时，只算其中一段会答非所问。 */
    private static final Pattern MORE_BEFORE = Pattern.compile("(?:" + SIGN + "|[和与及跟、])[\\s（(]*$");

    private static final Pattern MORE_AFTER = Pattern.compile("^[\\s）)]*" + SIGN);
    private static final Pattern WHOLE = Pattern.compile(LEXICON.alternatives("ratio.all"));

    private static String named(String group) {
        return "(?<" + group + ">" + Arithmetic.METRIC + ")";
    }

    /**
     * The division a question asks for, or null when there is none or more than one.
     *
     * @param plain the question with metric names blanked out, as long as the question
     */
    static @Nullable Ratio find(
            String question,
            String plain,
            List<Hit> hits,
            @Nullable QuestionFrame previous,
            Day today) {
        Ratio per = per(question, plain, hits, today);
        if (per != null) {
            return per;
        }
        String marked = Arithmetic.mark(question, plain);
        boolean grouped = hits.stream().anyMatch(h -> h.kind() == Kind.DIMENSION);
        List<Pattern> patterns = new ArrayList<>(List.of(DIVIDED, PARTS, PAIR));
        if (!grouped) {
            patterns.add(PAIR_PROPORTION);
        }
        Ratio found = null;
        for (Pattern p : patterns) {
            Matcher m = p.matcher(marked);
            for (int from = 0; m.find(from); from = m.start("b")) {
                String above = metric(question.substring(m.start("a"), m.end("a")), hits);
                Ratio one = of(m, question, plain, hits, above, today);
                if (one == null || found != null && !found.same(one)) {
                    return null;
                }
                found = found == null ? one : found.and(one);
            }
        }
        if (found != null || previous == null) {
            return found;
        }
        Matcher on = GOES_ON.matcher(marked);
        return on.find() && previous.metrics().size() == 1 && previous.calc() == null
                ? of(on, question, plain, hits, previous.metrics().getFirst(), today)
                : null;
    }

    /** 「每工时合格数量」是合格数量除以工时。两个指标名相连，只能按名称区分。 */
    private static @Nullable Ratio per(String question, String plain, List<Hit> hits, Day today) {
        List<Hit> metrics = hits.stream().filter(h -> h.kind() == Kind.METRIC).toList();
        for (Hit below : metrics) {
            for (Hit above : metrics) {
                Matcher m =
                        Pattern.compile(
                                        "(?<op>每)(?<b>"
                                                + Pattern.quote(below.matchedText())
                                                + ")\\s*的?\\s*(?<gap>)(?<a>"
                                                + Pattern.quote(above.matchedText())
                                                + ")(?<tail>)",
                                        Pattern.CASE_INSENSITIVE)
                                .matcher(question);
                if (!above.key().equals(below.key()) && m.find()) {
                    return of(m, question, plain, hits, above.key(), today);
                }
            }
        }
        return null;
    }

    private static @Nullable Ratio of(
            Matcher m,
            String question,
            String plain,
            List<Hit> hits,
            @Nullable String above,
            Day today) {
        String below = metric(question.substring(m.start("b"), m.end("b")), hits);
        int start = Math.min(m.start("a"), m.start("op"));
        int end = Math.max(Math.max(m.end("a"), m.end("b")), m.end("tail"));
        if (above == null
                || below == null
                || above.equals(below)
                || hits.stream()
                        .filter(h -> h.kind() == Kind.METRIC)
                        .anyMatch(h -> !h.key().equals(above) && !h.key().equals(below))
                || MORE_BEFORE.matcher(question.substring(0, start)).find()
                || MORE_AFTER.matcher(question.substring(end)).find()) {
            return null;
        }
        boolean part = m.group("op").startsWith("占");
        boolean goesOn = m.start("a") == m.end("a");
        String gap = TimePhrases.without(m.group("gap"), today).replaceAll("[\\s的]", "");
        Map<String, List<String>> own = new LinkedHashMap<>();
        String unknown = gap;
        for (Hit h : hits) {
            if (h.kind() == Kind.DIMENSION_VALUE && gap.contains(h.matchedText())) {
                own.computeIfAbsent(h.key(), k -> new ArrayList<>()).add(h.value());
                unknown = unknown.replace(h.matchedText(), "");
            }
        }
        boolean whole = WHOLE.matcher(gap).matches();
        if (!unknown.isEmpty() && !whole && !part) {
            return null;
        }
        // 没有筛选和分组时，「总订单数」就是订单数。
        boolean limited = goesOn || hits.stream().anyMatch(h -> h.kind() != Kind.METRIC);
        boolean apart = !gap.isEmpty() && (!whole || limited);
        StringBuilder rest = new StringBuilder(plain);
        Conditions.blank(rest, m.start("op"), m.end("op"));
        if (m.end("tail") > m.end("b")) {
            Conditions.blank(rest, m.end("b"), m.end("tail"));
        }
        return new Ratio(
                above,
                below,
                part,
                List.of(new Span(start, end)),
                apart ? gap : null,
                own,
                goesOn,
                false,
                rest.toString());
    }

    /** The metric whose name is all of a text, apart from 金额 and the like after it. */
    private static @Nullable String metric(String text, List<Hit> hits) {
        String t = text.toLowerCase(Locale.ROOT);
        return hits.stream()
                .filter(h -> h.kind() == Kind.METRIC)
                .filter(h -> t.startsWith(h.matchedText().toLowerCase(Locale.ROOT)))
                .max(Comparator.comparingInt(h -> h.matchedText().length()))
                .filter(h -> t.substring(h.matchedText().length()).matches(Arithmetic.MEASURED))
                .map(Hit::key)
                .orElse(null);
    }

    private boolean same(Ratio o) {
        return numerator.equals(o.numerator)
                && denominator.equals(o.denominator)
                && java.util.Objects.equals(apart, o.apart);
    }

    /** The same division said twice, as in GMV除以订单数趋势，GMV除以订单数超过300. */
    private Ratio and(Ratio o) {
        List<Span> all = new ArrayList<>(spans);
        all.addAll(o.spans);
        StringBuilder both = new StringBuilder(rest);
        for (int i = 0; i < both.length(); i++) {
            if (o.rest.charAt(i) == ' ') {
                both.setCharAt(i, ' ');
            }
        }
        return new Ratio(
                numerator, denominator, part, all, apart, own, goesOn, ranked, both.toString());
    }

    List<String> metrics() {
        return List.of(numerator, denominator);
    }

    /**
     * The same with whether the groups are ranked by a metric named before the ranking.
     *
     * @param at where the ranking starts; -1 when there is none
     */
    Ratio ranked(int at, String question, List<Hit> hits) {
        int from = spans.getFirst().start();
        String before = question.substring(0, Math.max(at, 0)).toLowerCase(Locale.ROOT);
        boolean other =
                !goesOn
                        && at < from
                        && hits.stream()
                                .filter(h -> h.kind() == Kind.METRIC)
                                .anyMatch(h ->
                                        before.contains(h.matchedText().toLowerCase(Locale.ROOT)));
        return new Ratio(numerator, denominator, part, spans, apart, own, goesOn, other, rest);
    }

    /**
     * The names found with this division read as the published metric that has the same formula; null
     * when there is none, or when the question says something about one of the two metrics alone.
     */
    @Nullable List<Hit> published(
            String question, List<Hit> hits, SemanticModel model, Scope scope) {
        Span span = spans.getFirst();
        String outside = question.substring(0, span.start()) + " " + question.substring(span.end());
        String words = outside.toLowerCase(Locale.ROOT);
        boolean alone =
                spans.size() == 1
                        && !goesOn
                        && apart == null
                        && hits.stream()
                                .noneMatch(h ->
                                        h.kind() == Kind.METRIC
                                                && words.contains(
                                                        h.matchedText().toLowerCase(Locale.ROOT)));
        String text = question.substring(span.start(), span.end());
        // 「除以上周GMV」中间有时间，整段替换会把时间一起去掉。
        if (!alone || TimePhrases.range(text, Day.plain(LocalDate.EPOCH)) != null) {
            return null;
        }
        Optional<Metric> same = equivalent(numerator, denominator, model, scope);
        if (same.isEmpty()) {
            return null;
        }
        Metric x = same.get();
        List<Hit> out = new ArrayList<>();
        out.add(new Hit(Kind.METRIC, x.key(), x.name(), "", x.name(), text, true, 1));
        hits.stream().filter(h -> h.kind() != Kind.METRIC).forEach(out::add);
        return out;
    }

    /** 普通除法和口语平摊共用同一条已发布口径匹配规则。 */
    static Optional<Metric> equivalent(
            String numerator, String denominator, SemanticModel model, Scope scope) {
        String expression = numerator + "/" + denominator;
        return model.metrics().stream()
                .filter(x -> x.type() == MetricType.COMPOSITE)
                .filter(x -> SemanticSearch.queryable(model, x, scope))
                .filter(x -> hasFormula(x, model, expression))
                .findFirst();
    }

    private static boolean hasFormula(Metric x, SemanticModel model, String expression) {
        String id = x.defaultCaliber();
        return id != null
                && model.caliber(id)
                        .map(c -> c.expression())
                        .map(e -> e.replaceAll("\\s+", "").replaceFirst("^\\((.*)\\)$", "$1"))
                        .filter(expression::equals)
                        .isPresent();
    }

    /** Whether one metric over the other is a proportion. Unknown units are not taken for equal. */
    static boolean sameUnit(List<String> metrics, SemanticModel model) {
        String above = unit(metrics.getFirst(), model);
        return !above.isEmpty() && above.equals(unit(metrics.getLast(), model));
    }

    /** The metric's unit; empty when it has none. */
    static String unit(String metric, SemanticModel model) {
        return model.metric(metric).map(Metric::unit).map(String::strip).orElse("");
    }
}
