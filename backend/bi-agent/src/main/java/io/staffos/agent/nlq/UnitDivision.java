package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * 「平均每吨货的运费」只说了分母的单位。同一份数据里恰好有一个可加指标使用这个单位时，按两个合计相除。「每天」「每小时」先是时间分组，不在此列。
 *
 * @param hits 原有名称，加上由单位确定的分母
 * @param ratio 两个指标的相除
 */
record UnitDivision(List<Hit> hits, Ratio ratio) {
    private static final Vocabulary RATES = Vocabulary.of("rates");

    /**
     * @param plain 去掉指标名称后的原句，长度与原句相同
     */
    static @Nullable UnitDivision find(
            String question, String plain, List<Hit> hits, SemanticModel model, Scope scope) {
        List<Hit> named = hits.stream().filter(h -> h.kind() == Kind.METRIC).toList();
        if (named.size() != 1 || !question.contains("每")) {
            return null;
        }
        Hit above = named.getFirst();
        MetricCaliber cost = sum(above.key(), model);
        if (cost == null) {
            return null;
        }
        Metric below = null;
        Matcher said = null;
        for (Metric m : model.metrics()) {
            if (m.key().equals(above.key())
                    || RATES.is("unit.period", m.unit())
                    || !SemanticSearch.queryable(model, m, scope)
                    || !sameRows(cost, sum(m.key(), model))) {
                continue;
            }
            Matcher phrase = phrase(m, above.matchedText()).matcher(question);
            if (!phrase.find()) {
                continue;
            }
            // 毛重和净重都按吨计时无法确定用哪一个。
            if (below != null || phrase.find(phrase.end())) {
                return null;
            }
            phrase.reset();
            below = phrase.find() ? m : null;
            said = phrase;
        }
        if (below == null || said == null || priced(above, below, cost, model, scope)) {
            return null;
        }
        int at = said.start();
        int until = said.start("above");
        StringBuilder rest = new StringBuilder(plain);
        Conditions.blank(rest, at, until);
        List<Hit> all = new ArrayList<>(hits);
        String words = question.substring(at, until);
        all.add(new Hit(Kind.METRIC, below.key(), below.name(), "", "unit", words, true, 1));
        var ratio =
                new Ratio(
                        above.key(),
                        below.key(),
                        false,
                        List.of(new Ratio.Span(at, said.end())),
                        null,
                        Map.of(),
                        false,
                        false,
                        rest.toString());
        return new UnitDivision(List.copyOf(all), ratio);
    }

    private static Pattern phrase(Metric below, String above) {
        Set<String> nouns = new LinkedHashSet<>(RATES.terms("unit.noun"));
        String name = below.name().replaceFirst("(?:数量|重量|数|量|重)$", "");
        if (name.length() >= 2) {
            nouns.add(name);
        }
        // 「每人的消费」可能是按人列出，计数单位要明说「平均」。吨和度电没有这种读法。
        boolean physical =
                !RATES.meaning("basis", below.unit()).isEmpty()
                        || RATES.is("unit.electricity", below.unit());
        return Pattern.compile(
                (physical ? "(?:平均)?" : "平均")
                        + "每[一1]?\\s*(?:"
                        + any(units(below.unit()))
                        + ")(?:"
                        + any(nouns)
                        + ")?\\s*的?\\s*(?:(?:"
                        + RATES.rx("unit.link")
                        + ")了?)?(?:多少|几)?\\s*(?<above>"
                        + Pattern.quote(above)
                        + ")",
                Pattern.CASE_INSENSITIVE);
    }

    private static Set<String> units(String unit) {
        Set<String> out = new LinkedHashSet<>();
        out.add(unit.strip());
        String same = UnitRateRequirement.canonical(unit);
        for (String key : RATES.keys("basis")) {
            RATES.terms(key).stream()
                    .filter(t -> UnitRateRequirement.canonical(t).equals(same))
                    .forEach(out::add);
        }
        return out;
    }

    private static String any(Set<String> words) {
        return words.stream()
                .sorted(java.util.Comparator.comparingInt(String::length).reversed())
                .map(Pattern::quote)
                .collect(Collectors.joining("|"));
    }

    /** 已有「元/吨」这类单价指标时，可能问的是单价，不替用户决定。用户查不了的指标不算。 */
    private static boolean priced(
            Hit above, Metric below, MetricCaliber cost, SemanticModel model, Scope scope) {
        String money = Ratio.unit(above.key(), model);
        String basis = UnitRateRequirement.canonical(below.unit());
        return model.metrics().stream()
                .filter(m -> !m.key().equals(above.key()) && !m.key().equals(below.key()))
                .filter(m -> SemanticSearch.queryable(model, m, scope))
                .filter(m ->
                        model.caliber(Objects.toString(m.defaultCaliber(), ""))
                                .filter(c -> cost.dataset().equals(c.dataset()))
                                .isPresent())
                .map(m -> m.unit().split("[/／]", -1))
                .anyMatch(u ->
                        u.length == 2
                                && u[0].strip().equals(money)
                                && UnitRateRequirement.canonical(u[1]).equals(basis));
    }

    /** 库存、余额也按 SUM 聚合，但一段时间只取期末值，不能与期间合计相除。 */
    private static @Nullable MetricCaliber sum(String metric, SemanticModel model) {
        Metric m = model.metric(metric).orElse(null);
        if (m == null || m.unit().isBlank() || m.unit().matches(".*[/／%％].*")) {
            return null;
        }
        MetricCaliber c = model.caliber(Objects.toString(m.defaultCaliber(), "")).orElse(null);
        var aggregation = c == null ? null : c.aggregation();
        return aggregation != null
                        && aggregation.fn() == AggFunction.SUM
                        && c.additivity() == Additivity.ADDITIVE
                ? c
                : null;
    }

    private static boolean sameRows(MetricCaliber a, @Nullable MetricCaliber b) {
        return b != null
                && a.dataset().equals(b.dataset())
                && Objects.equals(a.timeField(), b.timeField())
                && a.filters().equals(b.filters());
    }
}
