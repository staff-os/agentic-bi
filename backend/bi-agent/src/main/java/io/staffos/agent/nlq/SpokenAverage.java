package io.staffos.agent.nlq;

import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Metric;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** 每单位指标的两端均须独立绑定。不能因某列是唯一的金额或唯一数量就默认用它。 */
record SpokenAverage(SpokenCalculations source) {
    record Pair(Metric above, Metric below) {}

    @Nullable Pair match(String text, Map<String, List<Metric>> words) {
        if (!text.startsWith("平均每")) {
            return null;
        }
        String request = text.substring("平均每".length());
        var matches = new LinkedHashSet<Pair>();
        for (var denominator : source.metrics()) {
            if (!allowed(denominator)) {
                continue;
            }
            for (String name : denominators(denominator)) {
                if (name.isBlank() || !request.startsWith(name)) {
                    continue;
                }
                var what = request.substring(name.length()).replaceFirst("^的", "");
                for (var numerator : source.metrics()) {
                    if (!numerator.equals(denominator)
                            && source.summable(numerator)
                            && source.plainSum(numerator)
                            && sameTime(numerator, denominator)
                            && describes(numerator, denominator, what, words)) {
                        matches.add(new Pair(numerator, denominator));
                    }
                }
            }
        }
        return matches.size() == 1 ? matches.iterator().next() : null;
    }

    private boolean allowed(Metric m) {
        var c = source.model().caliber(m.defaultCaliber()).orElseThrow();
        if (m.unit().isBlank()
                || !c.filters().isEmpty()
                || !Objects.equals(source.ds().timeField(), c.timeField())) {
            return false;
        }
        var agg = c.aggregation();
        if (agg == null) {
            return false;
        }
        if (agg.fn() == AggFunction.COUNT) {
            return m.equals(source.count());
        }
        return source.summable(m) && !m.unit().contains("/") && !m.unit().equals("%");
    }

    private boolean sameTime(Metric m, Metric n) {
        return Objects.equals(
                source.model().caliber(m.defaultCaliber()).orElseThrow().timeField(),
                source.model().caliber(n.defaultCaliber()).orElseThrow().timeField());
    }

    private List<String> denominators(Metric m) {
        var names = new LinkedHashSet<String>();
        String unit = SpokenMetrics.unit(m);
        if (m.equals(source.count()) || RecordLanguage.noun(m).endsWith(unit)) {
            names.add(unit);
        }
        for (String noun : RecordLanguage.nouns(m)) {
            names.add(noun);
            names.add(unit + noun);
            names.add("个" + noun);
        }
        return List.copyOf(names);
    }

    private static boolean describes(
            Metric m, Metric denominator, String what, Map<String, List<Metric>> words) {
        if (what.isBlank()) {
            return false;
        }
        String unit = SpokenMetrics.unit(m);
        String stem =
                what.replaceFirst(
                        "(?:有多少|是多少|多少|几)" + java.util.regex.Pattern.quote(unit) + "$", "");
        if (unit.equals("元")) {
            stem = stem.replaceFirst("多少钱$", "");
        }
        stem = stem.replaceFirst("多少$", "");
        if (stem.isBlank()) {
            return false;
        }
        var values = words.getOrDefault(stem, List.of());
        if (!values.isEmpty()) {
            return values.contains(m);
        }
        if (words.getOrDefault(what, List.of()).contains(m)) {
            return true;
        }
        var names = List.copyOf(RecordLanguage.names(m));
        if (unit.equals("元")
                && names.stream().anyMatch(n -> RecordLanguage.quantityStem(n).equals(what))) {
            return true;
        }
        return !what.equals(stem)
                && what.endsWith(unit)
                && RecordLanguage.supports(stem, names)
                && RecordLanguage.supports(stem, List.copyOf(RecordLanguage.names(denominator)));
    }
}
