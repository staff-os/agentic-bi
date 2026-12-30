package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 两个量使用相同范围和相同分组。分母里复述的条件须逐项对应，不能把它理解成全部记录。 */
record SpokenRatioScope(
        Dimension dimension, String value, Dimension group, Metric numerator, Metric denominator) {
    private static final Vocabulary LEXICON = Vocabulary.of("spoken");

    private static final Pattern SCOPE =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:在|只看|仅看)?(.{1,32}?)(?:之?中|里|内)[，,](?:每|各)(?:{{ratio.counter}})?(.{1,12}?)各自的?(.{2,24}?)占该(.{1,12}?)该(.{2,32}?)的?(?:比例|比重|百分比)$"));

    static ParseOutcome.@Nullable Understood read(
            String text, Dates dates, SpokenCalculations source) {
        var bound = SpokenRatioScope.bind(text, source);
        if (bound == null) {
            return null;
        }
        var select = new SpokenCalculations.Selection(bound.dimension(), bound.value());
        var plan = source.division(bound.numerator(), bound.denominator(), select);
        return plan == null
                ? null
                : source.query(plan, dates, List.of(bound.group().key()), false, false);
    }

    private static @Nullable SpokenRatioScope bind(String text, SpokenCalculations source) {
        var m = SCOPE.matcher(text);
        var count = source.count();
        if (!m.matches() || count == null || !m.group(2).equals(m.group(4))) {
            return null;
        }
        String noun = count.name().replaceFirst("(?:数量|数)$", "");
        if (noun.length() < 2 || !m.group(1).endsWith(noun)) {
            return null;
        }
        String word =
                m.group(1).substring(0, m.group(1).length() - noun.length()).replaceFirst("的$", "");
        if (word.isBlank()) {
            return null;
        }
        var values =
                new SpokenValues(
                        source.ds(),
                        source.model(),
                        source.scope(),
                        source.queries(),
                        source.dimensions());
        var common = values.uniqueDimension(List.of(word));
        var groups = groups(source, m.group(2));
        if (common == null
                || groups.size() != 1
                || groups.contains(common)
                || !m.group(5).startsWith(common.name())) {
            return null;
        }
        var top = source.measure(m.group(3));
        if (top == null && m.group(3).matches(".{2,12}下来的.{1,3}数")) {
            String base = m.group(3).replaceFirst("下来的", "");
            top = source.measure(base);
            if (top != null && !m.group(3).endsWith("下来的" + top.unit() + "数")) {
                return null;
            }
        }
        var bottom =
                source.measure(m.group(5).substring(common.name().length()).replaceFirst("^的", ""));
        if (!compatible(source, top, bottom)) {
            return null;
        }
        return new SpokenRatioScope(common, common.normalize(word), groups.getFirst(), top, bottom);
    }

    private static List<Dimension> groups(SpokenCalculations source, String name) {
        return source.dimensions().stream()
                .filter(d ->
                        d.name().equals(name)
                                || d.synonyms().contains(name)
                                || d.name().equals(name + "目")
                                || d.name().equals(name + "份"))
                .toList();
    }

    private static boolean compatible(
            SpokenCalculations source, @Nullable Metric top, @Nullable Metric bottom) {
        if (top == null
                || bottom == null
                || top.equals(bottom)
                || !top.unit().equals(bottom.unit())
                || !source.summable(top)
                || !source.summable(bottom)
                || !source.plainSum(top)
                || !source.plainSum(bottom)) {
            return false;
        }
        var a = source.model().caliber(top.defaultCaliber()).orElseThrow();
        var b = source.model().caliber(bottom.defaultCaliber()).orElseThrow();
        return Objects.equals(a.timeField(), b.timeField());
    }
}
