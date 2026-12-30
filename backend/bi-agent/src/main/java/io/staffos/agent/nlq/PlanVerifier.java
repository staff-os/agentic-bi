package io.staffos.agent.nlq;

import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** 对照最终计划，差异仅含固定原因码。不能根据候选反推原句要求。 */
public final class PlanVerifier {
    private PlanVerifier() {}

    public enum Difference {
        VERSION,
        DATASET,
        MEASURE,
        GROUP,
        TIME,
        FILTER,
        HAVING,
        CALCULATION,
        ORDER,
        LIMIT,
        OPTIONS
    }

    public static Set<Difference> check(BoundRequest request, SemanticQuery candidate) {
        var expected = request.reference();
        var differences = EnumSet.noneOf(Difference.class);
        if (!expected.version().equals(candidate.version())) {
            differences.add(Difference.VERSION);
        }
        if (!Objects.equals(expected.dataset(), candidate.dataset())) {
            differences.add(Difference.DATASET);
        }
        if (!expected.metrics().equals(candidate.metrics())) {
            differences.add(Difference.MEASURE);
        }
        if (!expected.dimensions().equals(candidate.dimensions())) {
            differences.add(Difference.GROUP);
        }
        if (!Objects.equals(expected.time(), candidate.time())) {
            differences.add(Difference.TIME);
        }
        if (!sameConditions(expected.filters(), candidate.filters())) {
            differences.add(Difference.FILTER);
        }
        if (candidate.having() != null) {
            differences.add(Difference.HAVING);
        }
        if (!expected.derived().equals(candidate.derived())) {
            differences.add(Difference.CALCULATION);
        }
        if (!expected.orderBy().equals(candidate.orderBy())) {
            differences.add(Difference.ORDER);
        }
        if (candidate.limit() != null) {
            differences.add(Difference.LIMIT);
        }
        if (!expected.effectiveOptions().equals(candidate.effectiveOptions())) {
            differences.add(Difference.OPTIONS);
        }
        return Set.copyOf(differences);
    }

    /** 仅交换同层与条件的顺序。字段和值必须作为整体比较，不能把或条件拆平。 */
    private static boolean sameConditions(
            @Nullable FilterNode expected, @Nullable FilterNode actual) {
        if (Objects.equals(expected, actual)) {
            return true;
        }
        if (expected == null
                || actual == null
                || actual.or() != null
                || actual.field() != null
                || actual.op() != null
                || actual.value() != null) {
            return false;
        }
        var left = expected.and();
        var right = actual.and();
        return left != null
                && right != null
                && left.size() == right.size()
                && new HashSet<>(left).equals(new HashSet<>(right));
    }
}
