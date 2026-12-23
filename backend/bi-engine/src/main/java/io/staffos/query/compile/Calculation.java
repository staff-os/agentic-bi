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
 * {@code rank_bottom(gmv)} or {@code change(gmv)}.
 *
 * <p>Shares, averages and ranks are taken over all groups of the same period, or over the periods
 * when there are no groups, before having and limit remove any of them.
 */
record Calculation(Kind kind, String metric) {
  private static final Pattern CALL =
      Pattern.compile("\\s*([a-z_]+)\\s*\\(\\s*([\\p{L}_][\\p{L}\\p{N}_]*)\\s*\\)\\s*");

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
    /** The amount the metric moved by since the compared period. */
    CHANGE
  }

  /** The call in an expression; null for plain arithmetic. */
  static @Nullable Calculation parse(String expr) {
    Matcher m = CALL.matcher(expr);
    if (!m.matches()) {
      return null;
    }
    for (Kind k : Kind.values()) {
      if (k.name().toLowerCase(Locale.ROOT).equals(m.group(1))) {
        return new Calculation(k, m.group(2));
      }
    }
    throw new BiException(ErrorCode.INVALID_QUERY, "derived: unknown function " + m.group(1));
  }

  String label(String metric) {
    return switch (kind) {
      case SHARE -> metric + "占比";
      case DAILY -> "日均" + metric;
      case VS_AVERAGE -> metric + "较平均值";
      case RANK_TOP -> metric + "排名分位";
      case RANK_BOTTOM -> metric + "倒数排名分位";
      case CHANGE -> metric + "变化量";
    };
  }

  /** Whether the result keeps the metric's own unit; otherwise it is a proportion. */
  boolean keepsUnit() {
    return kind == Kind.DAILY || kind == Kind.CHANGE;
  }

  /** Whether it depends on which other groups are in the result. */
  boolean acrossGroups() {
    return kind != Kind.DAILY && kind != Kind.CHANGE;
  }

  /**
   * The window columns this calculation reads, by name.
   *
   * @param value the metric's value in the merged rows
   * @param partition PARTITION BY clause, or empty
   */
  Map<String, String> windows(String value, String partition, String column) {
    return switch (kind) {
      case SHARE -> Map.of(column + "__sum", "SUM(" + value + ") OVER (" + partition + ")");
      case VS_AVERAGE -> Map.of(column + "__avg", "AVG(" + value + ") OVER (" + partition + ")");
      case RANK_TOP, RANK_BOTTOM ->
          // 没有数据的分组排在最后，也不计入总数。
          Map.of(
              column + (kind == Kind.RANK_TOP ? "__rank" : "__rank_up"),
              "RANK() OVER ("
                  + (partition + " ORDER BY CASE WHEN " + value + " IS NULL THEN 1 ELSE 0 END, ")
                      .strip()
                  + " "
                  + value
                  + (kind == Kind.RANK_TOP ? " DESC)" : " ASC)"),
              column + "__groups",
              "COUNT(" + value + ") OVER (" + partition + ")");
      case DAILY, CHANGE -> Map.of();
    };
  }

  /**
   * The column's SQL over the merged rows extended with {@link #windows}.
   *
   * @param before the metric's value in the compared period; empty when nothing is compared
   */
  String sql(String value, String before, String m, String column, long days) {
    String w = m + "." + column;
    return switch (kind) {
      case SHARE -> "(" + value + " / NULLIF(" + w + "__sum, 0))";
      case VS_AVERAGE -> "(" + value + " / NULLIF(" + w + "__avg, 0) - 1)";
      case RANK_TOP -> "((" + w + "__rank - 1) * 1.0 / NULLIF(" + w + "__groups, 0))";
      case RANK_BOTTOM -> "((" + w + "__rank_up - 1) * 1.0 / NULLIF(" + w + "__groups, 0))";
      case CHANGE -> "(" + value + " - " + before + ")";
      case DAILY -> "(" + value + " / " + days + ".0)";
    };
  }
}
