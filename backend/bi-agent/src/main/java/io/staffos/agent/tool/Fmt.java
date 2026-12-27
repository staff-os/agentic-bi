package io.staffos.agent.tool;

import io.staffos.agent.nlq.Dates;
import io.staffos.agent.nlq.FrameText;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.time.ResolvedTime;
import io.staffos.review.Period;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Number and label formatting for Chinese business text. */
public final class Fmt {
    private static final Map<String, String> RANGES =
            Map.ofEntries(
                    Map.entry("today", "今天"),
                    Map.entry("yesterday", "昨天"),
                    Map.entry("this_week", "本周"),
                    Map.entry("last_week", "上周"),
                    Map.entry("this_month", "本月"),
                    Map.entry("last_month", "上月"),
                    Map.entry("this_quarter", "本季度"),
                    Map.entry("last_quarter", "上季度"),
                    Map.entry("this_year", "今年"),
                    Map.entry("ytd", "年初至今"),
                    Map.entry("last_year", "去年"));
    private static final Map<String, String> COMPARES =
            Map.of("wow", "周环比", "mom", "月环比", "yoy", "同比", "dod", "日环比", "pop", "环比上期");

    private Fmt() {}

    /** The dates a query covered, for the reviewer. */
    static @Nullable Period period(@Nullable ResolvedTime t) {
        return t == null ? null : new Period(t.start(), t.end());
    }

    /** 9722078 → 972.21 万; 0.0739 with percent format → 7.39%. */
    public static String number(double v, String format) {
        if ("percent".equals(format)) {
            double magnitude = Math.abs(v);
            if (magnitude > 0 && magnitude < 1e-8) {
                return v < 0 ? ">-0.000001%" : "<0.000001%";
            }
            if (magnitude > 0 && magnitude < 0.001) {
                return String.format(Locale.ROOT, magnitude < 1e-6 ? "%.6f%%" : "%.4f%%", v * 100);
            }
            return String.format(Locale.ROOT, "%.2f%%", v * 100);
        }
        double a = Math.abs(v);
        if (a >= 1e8) {
            return String.format(Locale.ROOT, "%.2f 亿", v / 1e8);
        }
        if (a >= 1e4) {
            return String.format(Locale.ROOT, "%.2f 万", v / 1e4);
        }
        if (a == Math.rint(a)) {
            return String.format(Locale.ROOT, "%.0f", v);
        }
        return String.format(Locale.ROOT, "%.2f", v);
    }

    /** Signed percentage: -0.046 → -4.60%. */
    public static String change(double v) {
        return String.format(Locale.ROOT, "%+.2f%%", v * 100);
    }

    /** Signed percentage points for ratio metrics: -0.0011 → -0.11 个百分点. */
    public static String points(double v) {
        return String.format(Locale.ROOT, "%+.2f 个百分点", v * 100);
    }

    /**
     * The signed difference of two values that cannot be compared by a percentage: 百分点 for rates, the
     * metric's own unit for anything else, e.g. 客单价.
     */
    public static String diff(double v, @Nullable String format) {
        if ("percent".equals(format)) {
            return points(v);
        }
        return (v > 0 ? "+" : "") + number(v, format == null ? "number" : format);
    }

    public static String range(TimeRange range) {
        LocalDate start = range.start();
        LocalDate end = range.end();
        if (start != null && end != null) {
            return new Dates(start, end).label();
        }
        String text = FrameText.range(range.relative(), range.n());
        return RANGES.getOrDefault(range.relative(), String.valueOf(text));
    }

    public static String compare(String compare) {
        return COMPARES.getOrDefault(compare, compare);
    }
}
