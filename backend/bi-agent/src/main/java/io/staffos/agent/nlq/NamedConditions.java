package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.FilterNode;
import io.staffos.semantic.model.Dimension;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 按原文绑定明确点名的维度条件。只接受单个条件、两个并列条件或两组完整配对，不猜操作符优先级。 */
final class NamedConditions {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final Pattern TERM =
            Pattern.compile(
                    LEXICON.expand("^([^，,=]{1,24}?)({{named.predicate}}|=)([^，,=]{1,32})$"));
    private static final Pattern LINK = Pattern.compile("(?:并且|而且|且|同时)");
    private static final Pattern EITHER = Pattern.compile("(?:或者|或)");
    private static final Pattern BOTH = Pattern.compile("(?:以及|和|与|、)");

    private NamedConditions() {}

    /** 明确的逻辑连接词前允许停顿，保留连接词本身和其余分句边界。 */
    static String joinClauses(String text) {
        return text.replaceAll(LEXICON.expand("[，,] *(?=或者|{{named.join}})"), "");
    }

    static @Nullable FilterNode read(String text, List<Dimension> visible) {
        String body = text.replaceFirst(LEXICON.expand("^(?:{{named.include}})"), "");
        if (body.length() > 128 || !body.matches(".*[为是于=].*")) {
            return null;
        }
        String[] parts = EITHER.split(body, -1);
        boolean pairs = parts.length == 1 && LINK.matcher(body).find();
        if (pairs) {
            parts = BOTH.split(body, -1);
        }
        if (parts.length > 2) {
            return null;
        }
        var left = branch(parts[0], visible);
        if (left == null || parts.length == 1) {
            return left;
        }
        var right = branch(parts[1], visible);
        if (right == null || left.equals(right) || left.isLeaf() != right.isLeaf()) {
            return null;
        }
        if (left.isLeaf()) {
            return pairs ? null : FilterNode.or(List.of(left, right));
        }
        var keys = left.leaves().stream().map(FilterNode::field).toList();
        var other = right.leaves().stream().map(FilterNode::field).toList();
        if (!keys.containsAll(other)) {
            return null;
        }
        return FilterNode.or(
                List.of(
                        left,
                        keys.equals(other) ? right : FilterNode.and(right.leaves().reversed())));
    }

    private static @Nullable FilterNode branch(String text, List<Dimension> visible) {
        if (text.startsWith("（") && text.endsWith("）")
                || text.startsWith("(") && text.endsWith(")")) {
            text = text.substring(1, text.length() - 1);
        }
        String[] words = LINK.split(text, -1);
        if (words.length > 2) {
            return null;
        }
        List<FilterNode> clauses = new ArrayList<>();
        for (String word : words) {
            var term = TERM.matcher(word);
            if (!term.matches()) {
                return null;
            }
            var dimensions =
                    visible.stream()
                            .filter(d ->
                                    d.name().equals(term.group(1))
                                            || d.synonyms().contains(term.group(1)))
                            .toList();
            if (dimensions.size() != 1) {
                return null;
            }
            var dim = dimensions.getFirst();
            if (clauses.stream().anyMatch(f -> dim.key().equals(f.field()))) {
                return null;
            }
            var value = term.group(3);
            if (value.matches(LEXICON.expand(".*(?:[()（）]|[><]|{{named.negate}}).*"))) {
                return null;
            }
            clauses.add(
                    FilterNode.leaf(
                            dim.key(),
                            term.group(2).startsWith("不") ? "ne" : "eq",
                            dim.normalize(value)));
        }
        return clauses.size() == 1 ? clauses.getFirst() : FilterNode.and(clauses);
    }

    /** 用每个维度的授权值域重新查验，字典中的别名只能帮助归一化。 */
    static boolean verified(FilterNode filter, SpokenCalculations source) {
        var leaves = filter.leaves();
        for (var field : leaves.stream().map(FilterNode::field).distinct().toList()) {
            if (field == null) {
                return false;
            }
            var values =
                    leaves.stream()
                            .filter(f -> field.equals(f.field()))
                            .map(f -> String.valueOf(f.value()))
                            .distinct()
                            .toList();
            var probe =
                    source.queries()
                            .values(field, source.ds(), source.model(), source.scope(), values);
            if (probe.isEmpty()
                    || !probe.get().complete()
                    || !probe.get().values().containsAll(values)) {
                return false;
            }
        }
        return true;
    }
}
