package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * 占比, 日均 and 两个指标的比例: what a question calculates from its metrics, and when that makes no sense.
 */
final class Calculations {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final Pattern DAILY =
            Pattern.compile("日均|天均|[每一][日天]的?平均(?:值|数)?|(?<![一二三四五六天])日平均|平均到?(?:每一?|一)[天日]");
    private static final Pattern SHARE =
            Pattern.compile(
                    "占总(?:体|量|额|数)?的?(?:比例|比重|百分比|份额)?|占(?:了|据|到|全部|整体)?\\s*的?(?:多少|多大|几成)|占比例?|占有率|比重|份额|百分比|比例");

    /** 占比的环比: the change of a share, not of the metric. */
    private static final Pattern SHARE_CHANGE =
            Pattern.compile(
                    "(?:"
                            + SHARE.pattern()
                            + ")(?:情况)?的?\\s*(?:"
                            + Change.WORDS
                            + "|比上|对比上|环比|同比)");

    /** 退款金额占GMV的比例: one metric over another. The metric names are blanks by now. */
    private static final Pattern OF_METRIC =
            Pattern.compile(LEXICON.expand("占\\s{2,}的?({{calculation.ratio}})"));

    private static final Pattern NONE =
            Pattern.compile(LEXICON.expand("(?:{{calculation.remove}})(?:占比|日均|比例)"));
    private static final int MAX_OPTIONS = 4;

    private Calculations() {}

    /**
     * What the words ask to calculate.
     *
     * @param calc {@link QuestionFrame#SHARE}, {@link QuestionFrame#DAILY}, {@link
     *     QuestionFrame#RATIO} or null
     * @param none whether the calculation of the previous answer is taken away
     * @param shareChange whether it is the change of a share that is asked for
     * @param ofMetric whether it is a share of a named metric
     * @param ratio the two metrics to divide; null when none are
     * @param rest the words without the calculation, as long as before
     */
    record Said(
            @Nullable String calc,
            boolean none,
            boolean shareChange,
            boolean ofMetric,
            @Nullable Ratio ratio,
            String rest) {
        /** The same words with a division read from them before. */
        Said dividing(Ratio ratio) {
            return new Said(QuestionFrame.RATIO, false, false, false, ratio, rest);
        }

        /** What to calculate after an answer that calculated {@code previous}. */
        @Nullable String after(@Nullable String previous) {
            return none || calc != null ? calc : previous;
        }
    }

    /**
     * @param plain the question with metric names blanked out, as names may contain such words
     * @param timeless the same with time phrases blanked out too: 占上周GMV的比例
     */
    static Said read(String plain, String timeless) {
        String rest = blank(NONE, plain);
        if (!rest.equals(plain)) {
            return new Said(null, true, false, false, null, rest);
        }
        boolean daily = DAILY.matcher(plain).find();
        Matcher of = OF_METRIC.matcher(timeless);
        boolean ofMetric = of.find();
        boolean share = ofMetric || SHARE.matcher(plain).find();
        StringBuilder left = new StringBuilder(blank(SHARE, blank(DAILY, plain)));
        if (ofMetric) {
            Conditions.blank(left, of.start(), of.start() + 1);
            Conditions.blank(left, of.start(1), of.end());
        }
        return new Said(
                share ? QuestionFrame.SHARE : daily ? QuestionFrame.DAILY : null,
                false,
                SHARE_CHANGE.matcher(plain).find(),
                ofMetric,
                null,
                left.toString());
    }

    /** The words that ask how a share changed, e.g. 占比的变化; null when there are none. */
    static @Nullable String shareChange(String question) {
        Matcher m = SHARE_CHANGE.matcher(question);
        return m.find() ? m.group() : null;
    }

    /** Whether words about a change are about the share: 占比环比下降, but not 占比超过30%且环比下降. */
    static boolean saysShareChange(String words) {
        return SHARE_CHANGE.matcher(words).find();
    }

    static boolean saysShare(String words) {
        return SHARE.matcher(words).find();
    }

    private static String blank(Pattern p, String s) {
        return p.matcher(s).replaceAll(m -> " ".repeat(m.group().length()));
    }

    /**
     * Why a frame cannot be calculated and what can be asked instead, or null when it can.
     *
     * @param question the message the choices replace
     */
    static ParseOutcome.@Nullable Clarify check(
            String question, QuestionFrame f, Said said, SemanticModel model, Scope scope) {
        if (said.ofMetric() && f.metrics().size() > 1) {
            return ask("这个比例还不能直接计算，可以先看原始数值：", question, model, f.calculated(null));
        }
        boolean part = QuestionFrame.SHARE.equals(f.calc()) || QuestionFrame.RATIO.equals(f.calc());
        if (part && f.compare() != null && f.grain() != null) {
            return ask(
                    "占比和比例的变化按整段时间计算，不能再按天、周、月或季度拆分，可以先看：",
                    question,
                    model,
                    f.grained(null),
                    f.compared(null));
        }
        if (QuestionFrame.RATIO.equals(f.calc())) {
            return ratio(question, f, said.ratio(), model);
        }
        if (QuestionFrame.SHARE.equals(f.calc())) {
            return share(question, f, model, scope);
        }
        if (QuestionFrame.DAILY.equals(f.calc())) {
            return daily(question, f, model, scope);
        }
        for (Threshold t : f.thresholds()) {
            if (Threshold.VS_AVERAGE.equals(t.kind())
                    && !Additive.overGroups(t.metric(), model, scope)) {
                return ask(
                        "「" + FrameText.metricName(model, t.metric()) + "」不能直接求平均值，可以先看全部：",
                        question,
                        model,
                        f.limited(List.of()));
            }
            if (t.ofChange() && (f.dimensions().isEmpty() || f.grain() != null)) {
                return ask(
                        "变化幅度按整段时间计算，不能再按天、周、月或季度筛选，可以先看：",
                        question,
                        model,
                        f.grained(null).limited(List.of()),
                        f.compared(null).limited(List.of()));
            }
        }
        return null;
    }

    /**
     * @param said the division as asked; null when it is the previous answer's
     */
    private static ParseOutcome.@Nullable Clarify ratio(
            String question, QuestionFrame f, @Nullable Ratio said, SemanticModel model) {
        String above = FrameText.metricName(model, f.metrics().getFirst());
        String below = FrameText.metricName(model, f.metrics().getLast());
        QuestionFrame listed = f.calculated(null);
        String apart = said == null ? null : said.apart();
        if (said != null && apart != null) {
            return ask(
                    "「" + above + "」和「" + apart + below + "」的范围不同，还不能相除，可以分别查看：",
                    question,
                    model,
                    onlyAbove(f, said),
                    onlyBelow(f, said));
        }
        String rates =
                names(
                        f,
                        model,
                        m -> model.metric(m).filter(x -> "percent".equals(x.format())).isPresent());
        if (!rates.isEmpty()) {
            return ask(rates + "本身是比率，不能再参与相除。可以先看原始数值：", question, model, listed);
        }
        if (said != null
                && said.part()
                && !Ratio.sameUnit(f.metrics(), model)
                && f.metrics().stream().noneMatch(m -> Ratio.unit(m, model).isEmpty())) {
            return ask(
                    "「" + above + "」和「" + below + "」单位不同，没有占比。可以改为相除，或者先看原始数值：",
                    question,
                    model,
                    f,
                    listed);
        }
        if (QuestionFrame.AMOUNT.equals(f.by())) {
            return ask("比例的变化还不能按变化量排名，可以先看：", question, model, f.ranked(null, false));
        }
        return said != null && said.ranked()
                ? ask("还不能先按一个指标排名，再计算比例。可以先看：", question, model, f.ranked(null, false))
                : null;
    }

    /** 「华东退款金额除以华南GMV」里的退款金额，只保留说在前面的筛选。 */
    private static QuestionFrame onlyAbove(QuestionFrame f, Ratio said) {
        Map<String, List<String>> filters = new LinkedHashMap<>(f.filters());
        said.own()
                .forEach((d, values) -> {
                    List<String> left =
                            filters.getOrDefault(d, List.of()).stream()
                                    .filter(v -> !values.contains(v))
                                    .toList();
                    if (left.isEmpty()) {
                        filters.remove(d);
                    } else {
                        filters.put(d, left);
                    }
                });
        return f.with(List.of(said.numerator()), f.dimensions(), filters, f.excluded());
    }

    private static QuestionFrame onlyBelow(QuestionFrame f, Ratio said) {
        if (said.own().isEmpty()) {
            return f.ranked(null, false)
                    .with(List.of(said.denominator()), List.of(), Map.of(), Map.of());
        }
        Map<String, List<String>> filters = new LinkedHashMap<>(f.filters());
        filters.putAll(said.own());
        return f.with(List.of(said.denominator()), f.dimensions(), filters, f.excluded());
    }

    private static ParseOutcome.@Nullable Clarify share(
            String question, QuestionFrame f, SemanticModel model, Scope scope) {
        String names = names(f, model, m -> !Additive.overGroups(m, model, scope));
        if (!names.isEmpty()) {
            return ask(names + "不能相加，没有占比。可以先看原始数值：", question, model, f.calculated(null));
        }
        if (f.dimensions().size() == 1) {
            String by = f.dimensions().getFirst();
            if (!f.filters().containsKey(by)) {
                return null;
            }
            // 只留下选中的几个再算占比，得到的不是它们占总体的比例。
            return ask(
                    "占比要包含全部" + FrameText.dimName(model, by) + "才有意义，可以改为：",
                    question,
                    model,
                    unfiltered(f, by),
                    f.calculated(null));
        }
        Set<String> by = new LinkedHashSet<>(f.dimensions());
        if (by.isEmpty()) {
            by.addAll(f.filters().keySet());
            by.addAll(Unsupported.splitKeys(f.metrics(), model, scope));
        }
        List<QuestionFrame> each = new ArrayList<>();
        for (String d : by) {
            QuestionFrame one = unfiltered(f, d);
            each.add(one.with(one.metrics(), List.of(d), one.filters(), one.excluded()));
        }
        return ask("占比需要按一个维度计算，你想看哪一个？", question, model, each.toArray(QuestionFrame[]::new));
    }

    private static ParseOutcome.@Nullable Clarify daily(
            String question, QuestionFrame f, SemanticModel model, Scope scope) {
        String names = names(f, model, m -> !Additive.overDays(m, model, scope));
        if (!names.isEmpty()) {
            return ask(names + "不能按天相加，没有日均值。可以先看原始数值：", question, model, f.calculated(null));
        }
        if (f.compare() != null) {
            return ask(
                    "日均值还不能和其他时期比较，可以先看：", question, model, f.compared(null), f.calculated(null));
        }
        return f.grain() == null
                ? null
                : ask(
                        "日均值按整段时间计算，不能再按天、周、月或季度拆分，可以先看：",
                        question,
                        model,
                        f.grained(null),
                        f.calculated(null));
    }

    private static QuestionFrame unfiltered(QuestionFrame f, String dimension) {
        Map<String, List<String>> filters = new LinkedHashMap<>(f.filters());
        filters.remove(dimension);
        return f.with(f.metrics(), f.dimensions(), filters, f.excluded());
    }

    private static String names(
            QuestionFrame f, SemanticModel model, java.util.function.Predicate<String> wrong) {
        return f.metrics().stream()
                .filter(wrong)
                .map(m -> "「" + FrameText.metricName(model, m) + "」")
                .collect(Collectors.joining());
    }

    private static ParseOutcome.Clarify ask(
            String ask, String question, SemanticModel model, QuestionFrame... instead) {
        return new ParseOutcome.Clarify(
                ask,
                "replace",
                question,
                java.util.Arrays.stream(instead)
                        .map(f -> FrameText.standalone(f, model))
                        .distinct()
                        .limit(MAX_OPTIONS)
                        .map(q -> new ParseOutcome.Clarify.Option(q, q))
                        .toList());
    }
}
