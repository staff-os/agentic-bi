package io.staffos.agent.nlq;

import io.staffos.query.protocol.FilterNode;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 两组成对成员组成两个交集的并集。无“的”时也须证明分词唯一，不猜列序或跨列笛卡尔积。 */
record PairedReading(CatalogRequest request) {
    private static final Pattern SHAPE =
            Pattern.compile(
                    "^(?:只统计|只看|只算|仅看|只合计|合计|限定|仅统计|统计|把|将)?([^，,]{3,36}?)(?:以及|或者|和|与|或|、)([^，,]{3,36}?)(?:[，,]|(?:这|以上)?(?:二|两|2)(?:个组合|组组合|种组合|组|项)的?)(.{2,32})$");

    ParseOutcome.@Nullable Understood read(String text) {
        var match = SHAPE.matcher(text);
        if (!match.matches() || !text.matches(".*(?:合计|总计|总和|一共|总共|共计|汇总|合起来|两组|组合|两项).*")) {
            return null;
        }
        var metric = request.measure(match.group(3));
        String a = match.group(1);
        String b = match.group(2);
        if (metric == null
                || !request.additive(metric)
                || a.equals(b)
                || a.contains("的") && b.contains("的")
                || a.matches("^(?:排除|去掉|不含|非|不要|不包括|剔除).*")) {
            return null;
        }
        var assignments = authorized(a, b);
        if (assignments == null) {
            return null;
        }
        var first = resolve(a, assignments);
        var second = resolve(b, assignments);
        if (first == null
                || second == null
                || first.equals(second)
                || !first.keySet().equals(second.keySet())) {
            return null;
        }
        var keys = List.copyOf(first.keySet());
        var groups = List.of(branch(keys, first), branch(keys, second));
        return request.answer(metric, FilterNode.or(groups), List.of(), null, null, null);
    }

    private static FilterNode branch(List<String> keys, Map<String, String> pair) {
        return FilterNode.and(
                keys.stream().map(k -> FilterNode.leaf(k, "eq", pair.get(k))).toList());
    }

    /** 每个维度只探测一次有限的前后缀。整段本身是合法成员，或同一词可匹配不同列时，不能自动切开。 */
    private @Nullable Map<String, List<Dimension>> authorized(String a, String b) {
        var words = new LinkedHashSet<String>();
        for (String part : List.of(a, b)) {
            words.add(part);
            for (int i = 2; i <= part.length() - 2; i++) {
                words.add(part.substring(0, i));
                words.add(part.substring(i).replaceFirst("^的", ""));
            }
        }
        var src = request.source();
        if (src.dimensions().size() > 8 || words.size() > 96) {
            return null;
        }
        Map<String, List<Dimension>> matches = new LinkedHashMap<>();
        for (var d : src.dimensions()) {
            var labels = words.stream().map(d::normalize).distinct().toList();
            var visible = src.queries().values(d.key(), src.ds(), src.model(), src.scope(), labels);
            if (visible.isEmpty() || !visible.get().complete()) {
                return null;
            }
            var domain = visible.get().values();
            for (String value : words) {
                if (domain.contains(d.normalize(value))) {
                    matches.computeIfAbsent(value, key -> new ArrayList<>()).add(d);
                }
            }
        }
        return matches.containsKey(a) || matches.containsKey(b) ? null : matches;
    }

    private static @Nullable Map<String, String> resolve(
            String text, Map<String, List<Dimension>> matches) {
        Map<String, String> answer = null;
        for (int i = 2; i <= text.length() - 2; i++) {
            String left = text.substring(0, i);
            String right = text.substring(i).replaceFirst("^的", "");
            var a = matches.get(left);
            var b = matches.get(right);
            if (a == null || b == null) {
                continue;
            }
            if (a.size() != 1
                    || b.size() != 1
                    || answer != null
                    || a.getFirst().equals(b.getFirst())) {
                return null;
            }
            var one = a.getFirst();
            var two = b.getFirst();
            answer = new LinkedHashMap<>();
            answer.put(one.key(), one.normalize(left));
            answer.put(two.key(), two.normalize(right));
        }
        return answer;
    }

    /** 防守其他入口已生成的并列多选，不能把文本交错的取值错误扩成四种组合。 */
    static boolean crossed(String text, FilterNode filter, SemanticModel model) {
        var sets =
                filter.leaves().stream()
                        .filter(f ->
                                "in".equals(f.op())
                                        && f.value() instanceof List<?> list
                                        && list.size() > 1)
                        .toList();
        if (sets.size() < 2) {
            return false;
        }
        for (int i = 0; i < sets.size(); i++) {
            for (int j = i + 1; j < sets.size(); j++) {
                var left = positions(sets.get(i), text, model);
                var right = positions(sets.get(j), text, model);
                if (left.size() >= 2
                        && right.size() >= 2
                        && left.getFirst() < right.getLast()
                        && right.getFirst() < left.getLast()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<Integer> positions(FilterNode f, String text, SemanticModel model) {
        var d = model.dimension(f.field()).orElse(null);
        if (d == null || !(f.value() instanceof List<?> list)) {
            return List.of();
        }
        List<Integer> offsets = new ArrayList<>();
        for (Object x : list) {
            if (x instanceof String key) {
                var variants = new ArrayList<>(List.of(key, d.text(key)));
                d.values().stream()
                        .filter(v -> v.value().equals(key))
                        .forEach(v -> variants.addAll(v.aliases()));
                variants.stream()
                        .filter(s -> !s.isEmpty() && text.contains(s))
                        .mapToInt(text::indexOf)
                        .min()
                        .ifPresent(offsets::add);
            }
        }
        return offsets.stream().distinct().sorted().toList();
    }
}
