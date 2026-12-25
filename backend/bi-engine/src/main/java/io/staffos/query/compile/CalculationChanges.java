package io.staffos.query.compile;

import io.staffos.query.compile.SemanticCompiler.BoundMetric;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.Derived;
import io.staffos.query.protocol.TimeSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * How much a share or a ratio changed since the compared period. A query that compares brings these
 * columns along, like it does for its metrics.
 *
 * <p>A proportion changes in percentage points ({@code <name>_wow_diff}); a ratio of different
 * units, e.g. 元/单, changes by a percentage ({@code <name>_wow}).
 */
final class CalculationChanges {
    private CalculationChanges() {}

    /**
     * @param now this period's value
     * @param before the compared period's value
     */
    private record Values(String now, String before) {}

    static void add(
            SemanticQuery q,
            TimeSpec spec,
            String m,
            List<BoundMetric> metrics,
            Map<String, String> exprs,
            Map<String, String> windows) {
        for (String compare : spec.compare()) {
            for (Derived d : q.derived()) {
                Values v = values(d, metrics, m, compare, windows);
                if (v == null) {
                    continue;
                }
                String name = name(d, metrics, compare);
                exprs.put(
                        name,
                        name.endsWith("_diff")
                                ? "(" + v.now + " - " + v.before + ")"
                                : "(" + v.now + " / NULLIF(" + v.before + ", 0) - 1)");
                exprs.put(d.name() + "_" + compare + "_prev", v.before);
            }
        }
    }

    private static @Nullable Values values(
            Derived d,
            List<BoundMetric> metrics,
            String m,
            String compare,
            Map<String, String> windows) {
        String suffix = "__prev_" + compare;
        Ratio ratio = Ratio.parse(d.expr(), metrics);
        if (ratio != null) {
            return new Values(ratio.sql(m, ""), ratio.sql(m, suffix));
        }
        BoundMetric bm = shared(d, metrics);
        if (bm == null) {
            return null;
        }
        String before = MetricBinding.value(bm, m, suffix);
        String total = bm.column() + suffix + "__sum";
        windows.put(total, "SUM(" + before + ") OVER ()");
        // 只在其中一期有数据的分组，另一期的占比是 0，不是未知。
        return new Values(
                part(MetricBinding.value(bm, m, ""), m + "." + bm.column() + "__sum"),
                part(before, m + "." + total));
    }

    private static String part(String value, String total) {
        return "(COALESCE(" + value + ", 0) / NULLIF(" + total + ", 0))";
    }

    /** The metric a share is of; null for other calculations. */
    private static @Nullable BoundMetric shared(Derived d, List<BoundMetric> metrics) {
        Calculation c = Ratio.matches(d.expr()) ? null : Calculation.parse(d.expr());
        return c == null || c.kind() != Calculation.Kind.SHARE
                ? null
                : OutputExpressions.metric(c.metric(), metrics);
    }

    private static String name(Derived d, List<BoundMetric> metrics, String compare) {
        Ratio ratio = Ratio.parse(d.expr(), metrics);
        return d.name() + "_" + compare + (ratio == null || ratio.proportion() ? "_diff" : "");
    }

    static List<OutputColumn> columns(SemanticQuery q, TimeSpec spec, List<BoundMetric> metrics) {
        List<OutputColumn> out = new ArrayList<>();
        for (String compare : spec.compare()) {
            for (Derived d : q.derived()) {
                String source = "expr:" + d.expr();
                Ratio ratio = Ratio.parse(d.expr(), metrics);
                BoundMetric bm = ratio == null ? shared(d, metrics) : null;
                if (ratio == null && bm == null) {
                    continue;
                }
                String label =
                        ratio == null
                                ? java.util.Objects.requireNonNull(bm).label() + "占比"
                                : ratio.label();
                String caliber = bm == null ? null : bm.caliber().id();
                out.add(
                        new OutputColumn(
                                name(d, metrics, compare),
                                "compare",
                                source,
                                label + " " + OutputColumns.compareLabel(compare),
                                caliber,
                                null,
                                "percent",
                                compare));
                out.add(
                        new OutputColumn(
                                d.name() + "_" + compare + "_prev",
                                "compare_base",
                                source,
                                label + " 对比期",
                                caliber,
                                null,
                                ratio == null || ratio.proportion() ? "percent" : "number",
                                compare));
            }
        }
        return out;
    }
}
