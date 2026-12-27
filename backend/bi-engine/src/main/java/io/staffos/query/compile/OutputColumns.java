package io.staffos.query.compile;

import io.staffos.query.compile.SemanticCompiler.BoundDim;
import io.staffos.query.compile.SemanticCompiler.BoundMetric;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.Derived;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Enums.Additivity;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Result column metadata: names, roles, labels and formats. */
final class OutputColumns {
    private OutputColumns() {}

    static boolean usesDiff(BoundMetric m) {
        return m.caliber().isRatio() || m.caliber().additivity() == Additivity.NON_ADDITIVE;
    }

    /** Whether a group can lack a value here although it has data: 分母为 0，或对比期没有数据。 */
    static boolean mayBeEmpty(OutputColumn c) {
        return "compare".equals(c.role())
                || c.ref().startsWith("expr:ratio(")
                || c.ref().startsWith("expr:delta(");
    }

    static List<OutputColumn> outputColumns(
            List<BoundMetric> metrics,
            List<BoundDim> dims,
            @Nullable String grain,
            SemanticQuery q,
            TimeSpec spec) {
        List<OutputColumn> out = new ArrayList<>();
        for (BoundDim d : dims) {
            out.add(
                    new OutputColumn(
                            d.column(),
                            "dimension",
                            "dim:" + d.dim().key(),
                            d.label(),
                            null,
                            null,
                            null,
                            null));
        }
        if (grain != null) {
            out.add(
                    new OutputColumn(
                            "period",
                            "time",
                            "time:" + grain,
                            grainLabel(grain),
                            null,
                            null,
                            "date",
                            null));
        }
        for (BoundMetric m : metrics) {
            out.add(metricColumn(m, m.column(), "metric", m.label(), null, m.metric().format()));
        }
        for (Derived d : q.derived()) {
            Calculation c = Ratio.matches(d.expr()) ? null : Calculation.parse(d.expr());
            // 是否连续涨跌只用来筛选，不作为一列数字展示。
            if (c == null || !c.kind().streak()) {
                out.add(derivedColumn(d, metrics, spec));
            }
        }
        for (String c : spec.compare()) {
            for (BoundMetric m : metrics) {
                String name = usesDiff(m) ? m.column() + "_" + c + "_diff" : m.column() + "_" + c;
                String format = usesDiff(m) ? m.metric().format() : "percent";
                out.add(
                        metricColumn(
                                m, name, "compare", m.label() + " " + compareLabel(c), c, format));
                out.add(
                        metricColumn(
                                m,
                                m.column() + "_" + c + "_prev",
                                "compare_base",
                                m.label() + " 对比期",
                                c,
                                m.metric().format()));
            }
        }
        out.addAll(CalculationChanges.columns(q, spec, metrics));
        return out;
    }

    static OutputColumn derivedColumn(Derived d, List<BoundMetric> metrics, TimeSpec spec) {
        String source = "expr:" + d.expr();
        Ratio ratio = Ratio.parse(d.expr(), metrics);
        if (ratio != null) {
            return ratio.column(d.name(), source);
        }
        Calculation c = Calculation.parse(d.expr());
        if (c == null) {
            if (d.name().startsWith("converted_") && metrics.size() == 1) {
                var m = metrics.getFirst();
                for (var unit : io.staffos.query.protocol.QuantityUnit.values()) {
                    if (d.equals(unit.from(m.metric().key(), m.metric().unit()))) {
                        return new OutputColumn(
                                d.name(),
                                "derived",
                                source,
                                m.label() + "（" + unit.label() + "）",
                                null,
                                unit.label(),
                                "number",
                                null);
                    }
                }
            }
            if ("per_quantity".equals(d.name()) && metrics.size() == 2) {
                var per = perQuantity(d, source, metrics);
                if (per != null) {
                    return per;
                }
            }
            if ("calculated_value".equals(d.name()) && metrics.size() == 2) {
                var value = arithmetic(d, source, metrics);
                if (value != null) {
                    return value;
                }
            }
            return new OutputColumn(
                    d.name(), "derived", source, d.name(), null, null, "number", null);
        }
        BoundMetric m = OutputExpressions.metric(c.metric(), metrics);
        return new OutputColumn(
                d.name(),
                "derived",
                source,
                c.label(
                        c.kind() == Calculation.Kind.DELTA && spec.compare().size() == 1
                                ? m.label() + " " + compareLabel(spec.compare().getFirst())
                                : m.label()),
                m.caliber().id(),
                c.keepsUnit() ? m.metric().unit() : null,
                c.keepsUnit() ? m.metric().format() : "percent",
                null);
    }

    private static @Nullable OutputColumn arithmetic(
            Derived d, String source, List<BoundMetric> metrics) {
        var left = metrics.getFirst();
        var right = metrics.getLast();
        // 仅对来自已绑定的同单位操作数、并以其中一项为基数的差额标注比例。
        if (!left.metric().unit().isBlank() && left.metric().unit().equals(right.metric().unit())) {
            String difference =
                    "(" + left.metric().key() + " - " + right.metric().key() + ") * 1.0 / ";
            for (var divisor : metrics) {
                if (d.expr().equals(difference + divisor.metric().key())) {
                    return new OutputColumn(
                            d.name(),
                            "derived",
                            source,
                            "(" + left.label() + " - " + right.label() + ") ÷ " + divisor.label(),
                            null,
                            null,
                            "percent",
                            null);
                }
            }
        }
        for (String op : List.of("+", "-", "*")) {
            if (d.expr().equals(left.metric().key() + " " + op + " " + right.metric().key())) {
                String unit =
                        "*".equals(op)
                                ? left.metric().unit() + "·" + right.metric().unit()
                                : left.metric().unit().equals(right.metric().unit())
                                        ? left.metric().unit()
                                        : null;
                return new OutputColumn(
                        d.name(),
                        "derived",
                        source,
                        left.label() + " " + op + " " + right.label(),
                        null,
                        unit,
                        "number",
                        null);
            }
        }
        return null;
    }

    /** 只为具有相同量纲、且表达式与已绑定操作数严格一致的每 N 单位换算添加说明。 */
    private static @Nullable OutputColumn perQuantity(
            Derived d, String source, List<BoundMetric> metrics) {
        var left = metrics.getFirst();
        var right = metrics.getLast();
        String unit = left.metric().unit();
        if (unit.isBlank() || !unit.equals(right.metric().unit())) {
            return null;
        }
        var match =
                java.util.regex.Pattern.compile(
                                java.util.regex.Pattern.quote(left.metric().key())
                                        + " \\* ([1-9][0-9]{0,4})\\.0 / "
                                        + java.util.regex.Pattern.quote(right.metric().key()))
                        .matcher(d.expr());
        if (!match.matches()) {
            return null;
        }
        return new OutputColumn(
                d.name(),
                "derived",
                source,
                "每" + match.group(1) + unit + right.label() + "对应的" + left.label(),
                null,
                unit,
                "number",
                null);
    }

    static OutputColumn metricColumn(
            BoundMetric m,
            String name,
            String role,
            String label,
            @Nullable String compare,
            String format) {
        return new OutputColumn(
                name,
                role,
                "metric:" + m.metric().key(),
                label,
                m.caliber().id(),
                m.metric().unit(),
                format,
                compare);
    }

    static String grainLabel(String grain) {
        return switch (grain) {
            case "day" -> "日";
            case "week" -> "周";
            case "month" -> "月";
            case "quarter" -> "季度";
            default -> "年";
        };
    }

    static String compareLabel(String c) {
        return switch (c) {
            case "yoy" -> "同比";
            case "mom" -> "月环比";
            case "wow" -> "周环比";
            case TimeSpec.POP -> "环比上期";
            default -> "日环比";
        };
    }
}
