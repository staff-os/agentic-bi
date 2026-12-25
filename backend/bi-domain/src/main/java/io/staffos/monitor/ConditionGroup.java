package io.staffos.monitor;

import java.util.List;
import java.util.function.DoubleFunction;

/**
 * The conditions of an alert and how they combine. Groups do not nest.
 *
 * @param match whether every condition or any one of them must hold
 * @param items the conditions, in the order they were written
 */
public record ConditionGroup(Match match, List<Condition> items) {

    /** How conditions combine. */
    public enum Match {
        ALL("全部满足"),
        ANY("任一满足");

        private final String label;

        Match(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public ConditionGroup {
        items = List.copyOf(items);
        if (items.size() == 1) {
            // One condition reads the same either way.
            match = Match.ALL;
        }
    }

    public static ConditionGroup of(Condition only) {
        return new ConditionGroup(Match.ALL, List.of(only));
    }

    public boolean single() {
        return items.size() == 1;
    }

    /** Whether some condition compares with the metric's history. */
    boolean anomaly() {
        return items.stream().anyMatch(c -> c.kind() == Condition.Kind.ANOMALY);
    }

    /** The comparisons the conditions need, each once. */
    List<String> compares() {
        return items.stream()
                .filter(c -> c.kind() == Condition.Kind.CHANGE)
                .map(Condition::compare)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
    }

    /** {@code 周环比下降超过 10%}, or {@code 任一满足：周环比下降超过 10%；异常下降}. */
    public String label(DoubleFunction<String> number) {
        String all = String.join("；", items.stream().map(c -> c.label(number)).toList());
        return single() ? all : match.label() + "：" + all;
    }
}
