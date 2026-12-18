package io.staffos.query.compile;

import java.util.Locale;

/** SQL dialect differences the compiler needs. */
public enum Dialect {
  H2("DOUBLE PRECISION"),
  POSTGRES("DOUBLE PRECISION"),
  STARROCKS("DOUBLE"),
  /** MySQL 5.7 has no CAST AS DOUBLE and no DATE_TRUNC. */
  MYSQL("DECIMAL(38, 10)");

  private final String doubleType;

  Dialect(String doubleType) {
    this.doubleType = doubleType;
  }

  public static Dialect of(String name) {
    return switch (name.toLowerCase(Locale.ROOT)) {
      case "h2" -> H2;
      case "postgres", "postgresql" -> POSTGRES;
      case "starrocks", "doris" -> STARROCKS;
      case "mysql" -> MYSQL;
      default -> throw new IllegalArgumentException("Unsupported dialect " + name);
    };
  }

  /** Floating point type used for every metric column so UNION branches line up. */
  public String doubleType() {
    return doubleType;
  }

  /** Truncates a date expression to the start of its period; weeks start on Monday. */
  public String bucket(String expr, String grain) {
    if ("day".equals(grain)) {
      return expr;
    }
    if (this == MYSQL) {
      return switch (grain) {
        case "week" -> "DATE(DATE_SUB(" + expr + ", INTERVAL WEEKDAY(" + expr + ") DAY))";
        case "month" -> "DATE(DATE_FORMAT(" + expr + ", '%Y-%m-01'))";
        case "quarter" ->
            "DATE(MAKEDATE(YEAR(" + expr + "), 1) + INTERVAL (QUARTER(" + expr + ") - 1) QUARTER)";
        case "year" -> "MAKEDATE(YEAR(" + expr + "), 1)";
        default -> throw new IllegalArgumentException("Unsupported grain " + grain);
      };
    }
    if (this == H2 && "week".equals(grain)) {
      // H2's DATE_TRUNC('week', ...) uses the JVM locale's first day of week (Sunday in en_US),
      // whereas iso_week always truncates to Monday like PostgreSQL and StarRocks.
      return "CAST(DATE_TRUNC('iso_week', " + expr + ") AS DATE)";
    }
    return "CAST(DATE_TRUNC('" + grain + "', " + expr + ") AS DATE)";
  }
}
