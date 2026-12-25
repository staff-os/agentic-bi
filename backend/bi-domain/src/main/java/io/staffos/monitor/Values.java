package io.staffos.monitor;

import io.staffos.query.compile.OutputColumn;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** Formats result values the way the web app does, so a digest reads like the dashboard. */
final class Values {
    private Values() {}

    static String cell(@Nullable Object value, OutputColumn column) {
        if (value == null) {
            return "—";
        }
        if (!(value instanceof Number n)) {
            return String.valueOf(value);
        }
        double v = n.doubleValue();
        if ("compare".equals(column.role()) && column.name().endsWith("_diff")) {
            return difference(v, column);
        }
        if ("percent".equals(column.format())
                || "%".equals(column.unit())
                || "compare".equals(column.role())) {
            return percent(v);
        }
        if ("currency".equals(column.format()) || "CNY".equals(column.unit())) {
            return money(v);
        }
        return number(v);
    }

    /** 比率的变化是百分点，客单价这类带单位的指标是差额。 */
    private static String difference(double v, OutputColumn column) {
        String sign = v > 0 ? "+" : "";
        if (column.format() == null || "percent".equals(column.format())) {
            return sign + fixed(v * 100) + "pp";
        }
        return sign
                + ("currency".equals(column.format()) || "CNY".equals(column.unit())
                        ? money(v)
                        : number(v));
    }

    static String percent(double rate) {
        return (rate > 0 ? "+" : "") + fixed(rate * 100) + "%";
    }

    static String money(double v) {
        return Math.abs(v) >= 10_000 ? "¥" + fixed(v / 10_000) + "万" : "¥" + fixed(v);
    }

    /** Whole numbers grouped, others with two decimals. */
    static String number(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e15) {
            return NumberFormat.getIntegerInstance(Locale.CHINA).format((long) v);
        }
        return fixed(v);
    }

    static String fixed(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    static @Nullable Double toDouble(@Nullable Object v) {
        return v instanceof Number n ? n.doubleValue() : null;
    }
}
