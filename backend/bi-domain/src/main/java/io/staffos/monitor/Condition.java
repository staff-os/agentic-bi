package io.staffos.monitor;

import io.staffos.analysis.SeriesAnalytics.Latest;
import java.util.function.DoubleFunction;
import org.jspecify.annotations.Nullable;

/**
 * One condition of an alert: the value against a threshold, its change against a comparison period,
 * or whether it leaves the normal range of its own history.
 *
 * @param kind threshold, change or anomaly
 * @param op for thresholds: {@code >}, {@code >=}, {@code <}, {@code <=}
 * @param value for thresholds: the threshold
 * @param compare for changes: dod, wow, mom or yoy
 * @param direction for changes and anomalies: down, up or either
 * @param percent for changes: how large a change fires, in percent
 */
public record Condition(
        Kind kind,
        @Nullable String op,
        @Nullable Double value,
        @Nullable String compare,
        @Nullable Direction direction,
        @Nullable Double percent) {

    /** Condition kinds. */
    public enum Kind {
        THRESHOLD,
        CHANGE,
        ANOMALY
    }

    /** Which way a change must go. */
    public enum Direction {
        DOWN,
        UP,
        EITHER
    }

    public static Condition threshold(String op, double value) {
        return new Condition(Kind.THRESHOLD, op, value, null, null, null);
    }

    public static Condition change(String compare, Direction direction, double percent) {
        return new Condition(Kind.CHANGE, null, null, compare, direction, percent);
    }

    public static Condition anomaly(Direction direction) {
        return new Condition(Kind.ANOMALY, null, null, null, direction, null);
    }

    /**
     * Whether an anomaly condition holds.
     *
     * @param latest the period against its history
     */
    public boolean holds(Latest latest) {
        return kind == Kind.ANOMALY
                && latest.anomalous()
                && switch (direction == null ? Direction.EITHER : direction) {
                    case DOWN -> latest.score() < 0;
                    case UP -> latest.score() > 0;
                    case EITHER -> true;
                };
    }

    /**
     * Whether a threshold or change condition holds.
     *
     * @param current the period's value
     * @param base the comparison period's value (changes only)
     */
    public boolean holds(@Nullable Double current, @Nullable Double base) {
        if (current == null || kind == Kind.ANOMALY) {
            return false;
        }
        if (kind == Kind.THRESHOLD) {
            double t = value == null ? 0 : value;
            return switch (op == null ? "" : op) {
                case ">" -> current > t;
                case ">=" -> current >= t;
                case "<" -> current < t;
                case "<=" -> current <= t;
                default -> false;
            };
        }
        Double rate = rate(current, base);
        if (rate == null) {
            return false;
        }
        double p = (percent == null ? 0 : percent) / 100.0;
        return switch (direction == null ? Direction.EITHER : direction) {
            case DOWN -> rate <= -p;
            case UP -> rate >= p;
            case EITHER -> Math.abs(rate) >= p;
        };
    }

    /** The change rate, or null when there is no usable comparison value. */
    public static @Nullable Double rate(@Nullable Double current, @Nullable Double base) {
        if (current == null || base == null || base == 0) {
            return null;
        }
        return (current - base) / Math.abs(base);
    }

    /**
     * The condition as it reads, e.g. {@code 周环比下降超过 10%}, {@code 低于 100万} or {@code 异常下降}.
     *
     * @param number writes the threshold
     */
    public String label(DoubleFunction<String> number) {
        if (kind == Kind.THRESHOLD) {
            String valueText = number.apply(value == null ? 0 : value);
            return switch (op == null ? "" : op) {
                case ">" -> "高于 " + valueText;
                case ">=" -> "不低于 " + valueText;
                case "<" -> "低于 " + valueText;
                default -> "不高于 " + valueText;
            };
        }
        String way =
                switch (direction == null ? Direction.EITHER : direction) {
                    case DOWN -> "下降";
                    case UP -> "上涨";
                    case EITHER -> kind == Kind.ANOMALY ? "波动" : "变化";
                };
        if (kind == Kind.ANOMALY) {
            return "异常" + way;
        }
        return compareLabel(compare)
                + way
                + "超过 "
                + Values.number(percent == null ? 0 : percent)
                + "%";
    }

    /** Chinese name of a comparison. */
    public static String compareLabel(@Nullable String compare) {
        return switch (compare == null ? "" : compare) {
            case "dod" -> "日环比";
            case "wow" -> "周环比";
            case "mom" -> "月环比";
            case "yoy" -> "同比";
            case "pop" -> "环比上期";
            default -> "对比";
        };
    }
}
