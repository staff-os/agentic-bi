package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.FilterNode;
import io.staffos.semantic.model.Metric;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 只组合能分别核实的限定。维度间排除取交集，同维度多个取值合成一次排除。 */
record QualifiedRequest(CatalogRequest request) {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final String NEGATIVE = LEXICON.expand("(?:{{qualified.exclude}})");
    private static final Pattern EXCLUDE =
            Pattern.compile(
                    "^"
                            + NEGATIVE
                            + "(.{1,22}?)(?:且|并且|并|同时|[，,])"
                            + NEGATIVE
                            + "(.{1,22}?)(?:之后|后)?(?:的|[，,])(.{2,36})$");
    private static final Pattern NEGATED_SET =
            Pattern.compile(
                    "^"
                            + NEGATIVE
                            + "([^，,、和与]{1,24})[、和与]([^，,、和与]{1,24}?)的(.{2,32}?)[，,？?](?:两者|两项|两类|两种|二者)?(?:都|同时|全部|均)(?:排除|去掉|剔除|不计入)(?:两类|两项|两种|两者|二者)?$");
    private static final Pattern COMPLEMENT =
            Pattern.compile(
                    "^"
                            + NEGATIVE
                            + "(.{1,24}?)[，,](?:只看|仅算|只统计|只算)?(?:其他|剩下|其余)(.{1,16}?)的(.{2,36})$");
    private static final Pattern OBJECT =
            Pattern.compile(
                    "^(.{1,24}?)的?(?:共|总共|一共)?有?(?:几|多少)(.{1,4}?)(?:用的是|属于|为|是|来自)(.{1,24})$");
    private static final Pattern QUANTITY =
            Pattern.compile("^(.{0,24}?)(?:合计|总共|一共|累计|共)(?:使用|用|耗用|消耗)了?(?:几|多少)(.{1,18})$");
    private static final Pattern UNGROUPED =
            Pattern.compile("^(.+?)[，,](?:不区分|不分|不用按|无需按)(.{1,18}?)(?:分组|拆分|统计)?$");

    ParseOutcome.@Nullable Understood read(String text) {
        var complement = COMPLEMENT.matcher(text);
        if (complement.matches()) {
            var d = named(complement.group(2));
            var metric = request.measure(complement.group(3));
            if (d == null || metric == null || !request.additive(metric)) {
                return null;
            }
            var predicate = request.selection(d.name() + "等于" + complement.group(1));
            return predicate == null
                    ? null
                    : request.answer(
                            metric,
                            FilterNode.leaf(d.key(), "ne", predicate.value()),
                            List.of(),
                            null,
                            null,
                            null);
        }
        var exclude = EXCLUDE.matcher(text);
        if (!exclude.matches()) {
            exclude = NEGATED_SET.matcher(text);
        }
        if (exclude.matches()) {
            var metric = request.measure(exclude.group(3));
            return metric == null || !request.additive(metric)
                    ? null
                    : pair(metric, exclude.group(1), exclude.group(2), true);
        }
        var records = OBJECT.matcher(text);
        if (records.matches()) {
            var src = request.source();
            var count = src.count();
            if (count == null
                    || !records.group(2).equals(count.unit())
                    || !new SpokenRowLimits(src.ds(), src.scope(), src.model(), src.metrics())
                            .recordKey(count)) {
                return null;
            }
            return pair(count, records.group(1), records.group(3), false);
        }
        var amount = QUANTITY.matcher(text);
        if (amount.matches()) {
            return quantity(amount.group(1), amount.group(2));
        }
        var ungrouped = UNGROUPED.matcher(text);
        if (ungrouped.matches() && request.dimension(ungrouped.group(2)) != null) {
            return request.filtered(ungrouped.group(1));
        }
        return scopedMeasure(text);
    }

    private io.staffos.semantic.model.@Nullable Dimension named(String text) {
        var choices =
                request.source().dimensions().stream()
                        .filter(d ->
                                d.name().equals(text)
                                        || d.synonyms().contains(text)
                                        || text.length() >= 2 && d.name().equals(text + "名称"))
                        .toList();
        return choices.size() == 1 ? choices.getFirst() : null;
    }

    /** 只认可与度量重复的动作、目录已声明的记录对象，或显式因果分类中的精确成员。 */
    private ParseOutcome.@Nullable Understood scopedMeasure(String text) {
        var clauses = Pattern.compile("^(.{2,32}?)的(.{2,36})$").matcher(text);
        if (!clauses.matches()) {
            return null;
        }
        var metric = request.measure(clauses.group(2));
        if (metric == null || !request.additive(metric)) {
            return null;
        }
        String scope = clauses.group(1);
        String stem = metric.name().replaceFirst(LEXICON.expand("(?:{{qualified.measure}})$"), "");
        if (stem.length() >= 2
                && !stem.equals(metric.name())
                && scope.startsWith(stem)
                && scope.length() > stem.length()) {
            var member = scope.substring(stem.length());
            var value = request.selection(member);
            if (value != null
                    && "eq".equals(value.op())
                    && request.selection(scope) == null
                    && !member.matches(LEXICON.expand("^(?:{{qualified.scope}}).*"))) {
                return request.answer(metric, value, List.of(), null, null, null);
            }
        }
        var reason = Pattern.compile("^(?:由于|因为|因)(.{1,18}?)(?:造成|导致|引起|引发)$").matcher(scope);
        if (reason.matches()) {
            var value = request.selection(reason.group(1));
            var dim =
                    value == null
                            ? null
                            : request.source().model().dimension(value.field()).orElse(null);
            if (dim != null
                    && "eq".equals(value.op())
                    && dim.name().matches(".+(?:原因|事由|成因|诱因|原因分类)")) {
                return request.answer(metric, value, List.of(), null, null, null);
            }
        }
        return null;
    }

    private ParseOutcome.@Nullable Understood pair(
            Metric metric, String left, String right, boolean exclude) {
        var a = request.selection(left);
        var b = request.selection(right);
        if (a == null || b == null || !"eq".equals(a.op()) || !"eq".equals(b.op()) || a.equals(b)) {
            return null;
        }
        FilterNode predicate;
        if (java.util.Objects.equals(a.field(), b.field())) {
            if (!exclude) {
                return null;
            }
            predicate = FilterNode.leaf(a.field(), "not_in", List.of(a.value(), b.value()));
        } else if (exclude) {
            predicate =
                    FilterNode.and(
                            List.of(
                                    FilterNode.leaf(a.field(), "ne", a.value()),
                                    FilterNode.leaf(b.field(), "ne", b.value())));
        } else {
            predicate = FilterNode.and(List.of(a, b));
        }
        return request.answer(metric, predicate, List.of(), null, null, null);
    }

    private ParseOutcome.@Nullable Understood quantity(String scope, String amount) {
        var options = new ArrayList<Metric>();
        var src = request.source();
        for (var metric : src.metrics()) {
            String unit = SpokenMetrics.unit(metric);
            if (unit.isEmpty()
                    || !amount.startsWith(unit)
                    || !src.plainSum(metric)
                    || !src.summable(metric)) {
                continue;
            }
            String noun = amount.substring(unit.length());
            if (noun.isEmpty() || !names(metric, noun)) {
                continue;
            }
            options.add(metric);
        }
        if (options.isEmpty() && scope.isEmpty()) {
            return classified(amount);
        }
        if (options.size() != 1) {
            return null;
        }
        var test = scope.isEmpty() ? null : request.selection(scope);
        return !scope.isEmpty() && test == null
                ? null
                : request.answer(options.getFirst(), test, List.of(), null, null, null);
    }

    /** 单位不是数量的充分证据，物品名还必须是当前可见的唯一维度值。 */
    private ParseOutcome.@Nullable Understood classified(String amount) {
        var src = request.source();
        var candidates =
                src.metrics().stream()
                        .filter(src::plainSum)
                        .filter(src::summable)
                        .filter(m -> !m.unit().isEmpty() && amount.startsWith(m.unit()))
                        .filter(m -> m.name().matches(LEXICON.expand(".*(?:{{qualified.usage}})$")))
                        .toList();
        if (candidates.size() != 1) {
            return null;
        }
        var quantity = candidates.getFirst();
        String name = amount.substring(quantity.unit().length());
        if (name.isEmpty()) {
            return null;
        }
        var d = request.values().uniqueDimension(List.of(name));
        return d == null
                ? null
                : request.answer(
                        quantity,
                        FilterNode.leaf(d.key(), "eq", d.normalize(name)),
                        List.of(),
                        null,
                        null,
                        null);
    }

    static boolean matchesUnit(Metric metric, String phrase) {
        var unit = SpokenMetrics.unit(metric);
        return !unit.isBlank()
                && phrase.startsWith(unit)
                && (phrase.equals(unit) || names(metric, phrase.substring(unit.length())));
    }

    private static boolean names(Metric metric, String noun) {
        var words = new ArrayList<>(metric.synonyms());
        words.add(metric.name());
        return words.stream()
                .anyMatch(w ->
                        w.equals(noun)
                                || w.equals("用" + noun + "量")
                                || w.replaceFirst(LEXICON.expand("(?:{{qualified.quantity}})$"), "")
                                        .equals(noun));
    }
}
