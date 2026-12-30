package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Enums;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 整体换成显式比值时，与首问共用已发布公式核验，拒绝局部条件和不明确的操作数。 */
public record EditedDivision(
        List<SemanticQuery.MetricRef> metrics, List<SemanticQuery.Derived> derived) {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final Pattern FORMULA =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:把|将)?(?:指标|公式|计算方式|计算口径)?(?:{{division.edit}})(?:计算)?(.{1,40}?)(?:除以|/|／|÷)(.{1,40}?)(?:的比值|的结果)?$"));

    public static boolean command(String word) {
        return FORMULA.matcher(word).matches();
    }

    public static @Nullable EditedDivision resolve(
            String word, SemanticModel model, Scope scope, String dataset) {
        var matched = FORMULA.matcher(word);
        if (!matched.matches()) {
            return null;
        }
        var above = operand(matched.group(1).strip(), model, scope, dataset);
        var below = operand(matched.group(2).strip(), model, scope, dataset);
        if (above == null || below == null || above.key().equals(below.key())) {
            return null;
        }
        var numerator = model.caliber(above.defaultCaliber()).orElseThrow();
        var denominator = model.caliber(below.defaultCaliber()).orElseThrow();
        if (!Objects.equals(numerator.timeField(), denominator.timeField())) {
            return null;
        }
        var published = Ratio.equivalent(above.key(), below.key(), model, scope);
        if (published.isPresent()) {
            var metric = published.get();
            return model.datasetsOf(metric.key()).equals(List.of(dataset))
                    ? new EditedDivision(
                            List.of(SemanticQuery.MetricRef.of(metric.key())), List.of())
                    : null;
        }
        var expression = "ratio(" + above.key() + ", " + below.key() + ")";
        return new EditedDivision(
                List.of(
                        SemanticQuery.MetricRef.of(above.key()),
                        SemanticQuery.MetricRef.of(below.key())),
                List.of(new SemanticQuery.Derived(QuestionFrame.RATIO_COLUMN, expression)));
    }

    private static @Nullable Metric operand(
            String word, SemanticModel model, Scope scope, String dataset) {
        var candidates =
                model.metrics().stream()
                        .filter(m ->
                                m.name().equalsIgnoreCase(word)
                                        || m.synonyms().stream().anyMatch(word::equalsIgnoreCase))
                        .filter(m ->
                                SemanticSearch.queryable(model, m, scope)
                                        && model.datasetsOf(m.key()).equals(List.of(dataset)))
                        .toList();
        if (candidates.size() != 1 || candidates.getFirst().unit().isBlank()) {
            return null;
        }
        var metric = candidates.getFirst();
        var c = model.caliber(metric.defaultCaliber()).orElseThrow();
        var a = c.aggregation();
        return a != null
                        && c.additivity() == Enums.Additivity.ADDITIVE
                        && (a.fn() == Enums.AggFunction.SUM || a.fn() == Enums.AggFunction.COUNT)
                ? metric
                : null;
    }
}
