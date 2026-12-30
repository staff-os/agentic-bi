package io.staffos.agent;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.semantic.model.Enums;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 只改用户点名的一个操作数。保留另一个操作数及分子自己的条件，不把子集条件提到全局。 */
record RatioEdit(int index, String name) {
    private static final Vocabulary LEXICON = Vocabulary.of("edit");

    private static final Pattern ONE_SIDE =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:只)?(?:把|将)?(分子|分母)(?:的指标|指标)?(?:{{ratio.replace}})(.{2,40})$"));

    static @Nullable RatioEdit parse(String word) {
        var matcher = ONE_SIDE.matcher(word);
        return matcher.matches()
                ? new RatioEdit("分子".equals(matcher.group(1)) ? 0 : 1, matcher.group(2))
                : null;
    }

    private static String operand(MetricRef ref) {
        return ref.projection() == null ? ref.metric() : SemanticQuery.Projection.COLUMN;
    }

    /** 整体重写比值时，保留原公共范围。若含未被重述的局部子集则不得重写。 */
    static boolean replaceableFormula(SemanticQuery q) {
        var time = q.time();
        return simple(q)
                && q.metrics().stream().noneMatch(m -> m.projection() != null)
                && time != null
                && time.field() == null
                && time.compare().isEmpty()
                && q.limit() == null
                && q.orderBy().isEmpty();
    }

    static boolean simple(SemanticQuery q) {
        if (q.metrics().size() != 2
                || q.derived().size() != 1
                || q.having() != null
                || q.detailRows()
                || q.metrics().stream()
                        .anyMatch(m ->
                                m.alias() != null
                                        || m.caliber() != null
                                        || m.projection() != null
                                                && !"subset".equals(m.projection().operation()))) {
            return false;
        }
        var formula = q.derived().getFirst();
        return formula.expr()
                        .replaceAll("\\s+", "")
                        .equals(
                                "ratio("
                                        + operand(q.metrics().getFirst())
                                        + ","
                                        + operand(q.metrics().getLast())
                                        + ")")
                && q.orderBy().stream().allMatch(order -> order.field().equals(formula.name()));
    }

    SemanticQuery.@Nullable Derived apply(
            SemanticQuery q,
            List<MetricRef> metrics,
            SemanticModel model,
            Scope scope,
            String source) {
        if (!simple(q)) {
            return null;
        }
        var old = metrics.get(index);
        var prior = model.metric(old.metric()).orElseThrow();
        var matches =
                model.metrics().stream()
                        .filter(m -> m.name().equals(name) || m.synonyms().contains(name))
                        .filter(m ->
                                SemanticSearch.queryable(model, m, scope)
                                        && model.datasetsOf(m.key()).equals(List.of(source)))
                        .toList();
        if (matches.size() != 1 || !compatible(prior, matches.getFirst(), model)) {
            return null;
        }
        var replacement = matches.getFirst();
        var next = new MetricRef(replacement.key(), null, null, old.projection());
        if (next.equals(metrics.get(1 - index))) {
            return null;
        }
        metrics.set(index, next);
        return new SemanticQuery.Derived(
                q.derived().getFirst().name(),
                "ratio(" + operand(metrics.getFirst()) + ", " + operand(metrics.getLast()) + ")");
    }

    private static boolean compatible(Metric a, Metric b, SemanticModel model) {
        if (a.key().equals(b.key()) || a.unit().isBlank() || !a.unit().equals(b.unit())) {
            return false;
        }
        var x = model.caliber(a.defaultCaliber()).orElseThrow();
        var y = model.caliber(b.defaultCaliber()).orElseThrow();
        var first = x.aggregation();
        var next = y.aggregation();
        return first != null
                && next != null
                && first.fn() == next.fn()
                && x.additivity() == Enums.Additivity.ADDITIVE
                && y.additivity() == Enums.Additivity.ADDITIVE
                && Objects.equals(x.timeField(), y.timeField())
                && x.dataset().equals(y.dataset())
                && x.filters().equals(y.filters());
    }

    static String explain(SemanticQuery query, SemanticModel model) {
        return "计算："
                + label(query.metrics().getFirst(), model)
                + "除以"
                + label(query.metrics().getLast(), model);
    }

    private static String label(MetricRef ref, SemanticModel model) {
        String name = model.metric(ref.metric()).orElseThrow().name();
        var p = ref.projection();
        if (p == null) {
            return name;
        }
        var dimension = model.dimension(p.field()).orElseThrow();
        return dimension.name() + "为" + dimension.text(p.value()) + "的" + name;
    }
}
