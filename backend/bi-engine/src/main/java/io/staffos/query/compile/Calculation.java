package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A derived column that looks beyond its own row, written as one function call over a metric of the
 * query: {@code share(gmv)}, {@code daily(gmv)}, {@code vs_average(gmv)}, {@code rank_top(gmv)},
 * {@code rank_bottom(gmv)}, {@code falls(gmv, 3)}, {@code rises(gmv, 3)} or {@code delta(gmv)}. For
 * one metric over another see {@link Ratio}.
 *
 * <p>Shares, averages and ranks are taken over all groups of the same period, or over the periods
 * when there are no groups, before having and limit remove any of them.
 */
record Calculation(Kind kind, String metric, @Nullable String count) {
    /** 连续变化最多比较的期数。 */
    static final int MAX_STREAK = 24;

    private static final Pattern CALL =
            Pattern.compile(
                    "\\s*([a-z_]+)\\s*\\(\\s*([\\p{L}_][\\p{L}\\p{N}_]*)\\s*(?:,\\s*([\\p{L}\\p{N}_]+)\\s*)?\\)\\s*");

    /** The functions of the protocol. */
    enum Kind {
        /** This group's part of all groups, 0 to 1. */
        SHARE,
        /** The total divided by the calendar days of the period. */
        DAILY,
        /** Relative distance to the plain average of all groups; 0.1 is 10% above it. */
        VS_AVERAGE,
        /** Part of the groups that rank ahead, highest value first; {@code < 0.1} keeps the top 10%. */
        RANK_TOP,
        /** The same from the lowest value up; {@code < 0.1} keeps the bottom 10%. */
        RANK_BOTTOM,
        /** 1 on the last period when the metric fell in each of the last n periods, otherwise 0. */
        FALLS,
        /** The same for rises. */
        RISES,
        /** The change to the compared period in the metric's own unit. */
        DELTA;

        boolean streak() {
            return this == FALLS || this == RISES;
        }

        /** Whether it depends on which other groups are in the result. */
        boolean acrossGroups() {
            return this == SHARE || this == VS_AVERAGE || this == RANK_TOP || this == RANK_BOTTOM;
        }
    }

    /** The call in an expression; null for plain arithmetic. */
    static @Nullable Calculation parse(String expr) {
        Matcher m = CALL.matcher(expr);
        if (!m.matches()) {
            return null;
        }
        for (Kind k : Kind.values()) {
            if (k.name().toLowerCase(Locale.ROOT).equals(m.group(1))) {
                String count = m.group(3);
                if ((count != null) != k.streak()
                        || k.streak() && !String.valueOf(count).matches("[1-9][0-9]?")) {
                    throw new BiException(
                            ErrorCode.INVALID_QUERY, "derived: wrong arguments for " + m.group(1));
                }
                Calculation c = new Calculation(k, m.group(2), count);
                if (k.streak() && c.periods() > MAX_STREAK) {
                    throw new BiException(ErrorCode.INVALID_QUERY, "连续变化最多比较 " + MAX_STREAK + " 期");
                }
                return c;
            }
        }
        throw new BiException(ErrorCode.INVALID_QUERY, "derived: unknown function " + m.group(1));
    }

    /** How many changes in a row are asked for. */
    int periods() {
        return Integer.parseInt(java.util.Objects.requireNonNull(count));
    }

    String label(String metric) {
        return switch (kind) {
            case SHARE -> metric + "占比";
            case DAILY -> "日均" + metric;
            case VS_AVERAGE -> metric + "较平均值";
            case RANK_TOP -> metric + "排名分位";
            case RANK_BOTTOM -> metric + "倒数排名分位";
            case FALLS -> metric + "连续下降";
            case RISES -> metric + "连续上升";
            case DELTA -> metric + "变化量";
        };
    }

    /** Whether the result keeps the metric's own unit; otherwise it is a proportion. */
    boolean keepsUnit() {
        return kind == Kind.DAILY || kind == Kind.DELTA;
    }

    /**
     * The window columns this calculation reads, by name.
     *
     * @param value the metric's value in the merged rows
     * @param partition PARTITION BY clause, or empty; the groups themselves for a streak
     */
    Map<String, String> windows(String value, String partition, String column) {
        return switch (kind) {
            case SHARE -> Map.of(column + "__sum", "SUM(" + value + ") OVER (" + partition + ")");
            case VS_AVERAGE ->
                    Map.of(column + "__avg", "AVG(" + value + ") OVER (" + partition + ")");
            case RANK_TOP, RANK_BOTTOM ->
                    // 没有数据的分组排在最后，也不计入总数。
                    Map.of(
                            column + (kind == Kind.RANK_TOP ? "__rank" : "__rank_up"),
                            "RANK() OVER ("
                                    + (partition
                                                    + " ORDER BY CASE WHEN "
                                                    + value
                                                    + " IS NULL THEN 1 ELSE 0 END, ")
                                            .strip()
                                    + " "
                                    + value
                                    + (kind == Kind.RANK_TOP ? " DESC)" : " ASC)"),
                            column + "__groups",
                            "COUNT(" + value + ") OVER (" + partition + ")");
            case FALLS, RISES -> {
                // 逐期取前一行的写法在各数据库里通用，不依赖 LAG。
                Map<String, String> before = new java.util.TreeMap<>();
                for (int i = 1; i <= periods(); i++) {
                    before.put(
                            column + "__before" + i,
                            "MAX("
                                    + value
                                    + ") OVER ("
                                    + (partition + " ORDER BY ").strip()
                                    + " period ROWS BETWEEN "
                                    + i
                                    + " PRECEDING AND "
                                    + i
                                    + " PRECEDING)");
                }
                yield before;
            }
            case DAILY, DELTA -> Map.of();
        };
    }

    /**
     * The column's SQL over the merged rows extended with {@link #windows}.
     *
     * @param than the compared period's value for a change; empty otherwise
     */
    String sql(String value, String m, String column, long days, String than) {
        String w = m + "." + column;
        return switch (kind) {
            case SHARE -> "(" + value + " / NULLIF(" + w + "__sum, 0))";
            case VS_AVERAGE -> "(" + value + " / NULLIF(" + w + "__avg, 0) - 1)";
            case RANK_TOP -> "((" + w + "__rank - 1) * 1.0 / NULLIF(" + w + "__groups, 0))";
            case RANK_BOTTOM -> "((" + w + "__rank_up - 1) * 1.0 / NULLIF(" + w + "__groups, 0))";
            case DAILY -> "(" + value + " / " + days + ".0)";
            case DELTA -> "(" + value + " - " + than + ")";
            case FALLS, RISES -> {
                StringBuilder all = new StringBuilder("(CASE WHEN ");
                String now = value;
                for (int i = 1; i <= periods(); i++) {
                    String before = w + "__before" + i;
                    all.append(i == 1 ? "" : " AND ").append(now);
                    all.append(kind == Kind.FALLS ? " < " : " > ").append(before);
                    now = before;
                }
                yield all.append(" THEN 1 ELSE 0 END)").toString();
            }
        };
    }
}
