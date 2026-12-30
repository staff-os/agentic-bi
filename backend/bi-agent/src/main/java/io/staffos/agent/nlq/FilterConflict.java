package io.staffos.agent.nlq;

import io.staffos.query.protocol.FilterNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** 仅依据确定的集合关系判断矛盾。不同或分支互不排斥，空查询结果不能反推条件矛盾。 */
final class FilterConflict {
    static final String HINT = "同一字段的筛选条件互相矛盾，请确认要保留和排除哪些值。";

    private FilterConflict() {}

    static boolean impossible(@Nullable FilterNode tree) {
        return tree != null && !tree.isLeaf() && impossible(tree, List.of());
    }

    private static boolean impossible(FilterNode tree, List<FilterNode> inherited) {
        List<FilterNode> terms = new ArrayList<>(inherited);
        List<List<FilterNode>> alternatives = new ArrayList<>();
        collect(tree, terms, alternatives);
        Map<String, Domain> fields = new HashMap<>();
        for (var term : terms) {
            var key = term.field();
            if (key != null
                    && fields.computeIfAbsent(key, unused -> new Domain()).conflicts(term)) {
                return true;
            }
        }
        return alternatives.stream()
                .anyMatch(group ->
                        !group.isEmpty()
                                && group.stream().allMatch(branch -> impossible(branch, terms)));
    }

    private static void collect(
            FilterNode node, List<FilterNode> terms, List<List<FilterNode>> alternatives) {
        var all = node.and();
        var any = node.or();
        if (all != null) {
            all.forEach(child -> collect(child, terms, alternatives));
        } else if (any != null) {
            alternatives.add(any);
        } else {
            terms.add(node);
        }
    }

    private static final class Domain {
        private final Set<Object> rejected = new HashSet<>();
        private final Set<Object> kept = new HashSet<>();
        private boolean restricted;
        private boolean missing;
        private boolean present;

        boolean conflicts(FilterNode term) {
            var value = term.value();
            if (value == null) {
                return false;
            }
            switch (String.valueOf(term.op())) {
                case "is_null" -> {
                    missing |= Boolean.TRUE.equals(value);
                    present |= Boolean.FALSE.equals(value);
                }
                case "eq", "in" -> {
                    present = true;
                    Set<Object> wanted = values(value);
                    if (restricted) {
                        kept.retainAll(wanted);
                    } else {
                        kept.addAll(wanted);
                        restricted = true;
                    }
                }
                case "ne", "not_in" -> rejected.addAll(values(value));
                default -> {
                    return false;
                }
            }
            return missing && present || restricted && rejected.containsAll(kept);
        }

        private static Set<Object> values(Object value) {
            Collection<?> raw = value instanceof Collection<?> list ? list : List.of(value);
            Set<Object> result = new HashSet<>();
            for (var v : raw) {
                result.add(
                        v instanceof Number n
                                ? new BigDecimal(n.toString()).stripTrailingZeros()
                                : v);
            }
            return result;
        }
    }
}
