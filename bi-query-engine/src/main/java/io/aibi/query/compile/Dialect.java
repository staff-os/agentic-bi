package io.aibi.query.compile;

import java.util.Locale;

/** SQL dialect differences the compiler needs. */
public enum Dialect {
  H2("DOUBLE PRECISION"),
  POSTGRES("DOUBLE PRECISION"),
  STARROCKS("DOUBLE");

  private final String doubleType;

  Dialect(String doubleType) {
    this.doubleType = doubleType;
  }

  public static Dialect of(String name) {
    return switch (name.toLowerCase(Locale.ROOT)) {
      case "h2" -> H2;
      case "postgres", "postgresql" -> POSTGRES;
      case "starrocks", "doris" -> STARROCKS;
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
    return "CAST(DATE_TRUNC('" + grain + "', " + expr + ") AS DATE)";
  }
}
