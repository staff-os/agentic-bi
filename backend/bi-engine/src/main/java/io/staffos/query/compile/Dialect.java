package io.staffos.query.compile;

import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.AggFunction;
import java.util.Locale;
import java.util.regex.Pattern;

/** SQL dialect differences the compiler needs. */
public enum Dialect {
  H2("DOUBLE PRECISION"),
  POSTGRES("DOUBLE PRECISION"),
  STARROCKS("DOUBLE"),
  /** MySQL 5.7 has no CAST AS DOUBLE and no DATE_TRUNC. */
  MYSQL("DECIMAL(38, 10)"),
  SQLSERVER("FLOAT"),
  ORACLE("NUMBER"),
  /** Only a Nullable type can hold NULL, and a cast to any other type fails on one. */
  CLICKHOUSE("Nullable(Float64)");

  /** SQL Server types whose sums and averages neither overflow nor drop decimals. */
  private static final Pattern SUMMABLE = Pattern.compile("(DECIMAL|NUMERIC|FLOAT|REAL).*");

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
      case "sqlserver" -> SQLSERVER;
      case "oracle" -> ORACLE;
      case "clickhouse" -> CLICKHOUSE;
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
    if (this == SQLSERVER) {
      String quarter = "(DATEPART(QUARTER, " + expr + ") - 1) * 3 + 1";
      return switch (grain) {
        // 1900-01-01 was a Monday; DATEPART(WEEKDAY) would depend on the login's language.
        case "week" ->
            "DATEADD(DAY, -(DATEDIFF(DAY, '19000101', "
                + expr
                + ") % 7), CAST("
                + expr
                + " AS DATE))";
        case "month" -> "DATEFROMPARTS(YEAR(" + expr + "), MONTH(" + expr + "), 1)";
        case "quarter" -> "DATEFROMPARTS(YEAR(" + expr + "), " + quarter + ", 1)";
        case "year" -> "DATEFROMPARTS(YEAR(" + expr + "), 1, 1)";
        default -> throw new IllegalArgumentException("Unsupported grain " + grain);
      };
    }
    if (this == ORACLE) {
      return switch (grain) {
        // IW starts on Monday, whatever the territory of the session.
        case "week" -> "TRUNC(" + expr + ", 'IW')";
        case "month" -> "TRUNC(" + expr + ", 'MM')";
        case "quarter" -> "TRUNC(" + expr + ", 'Q')";
        case "year" -> "TRUNC(" + expr + ", 'YYYY')";
        default -> throw new IllegalArgumentException("Unsupported grain " + grain);
      };
    }
    if (this == CLICKHOUSE) {
      return switch (grain) {
        case "week" -> "toMonday(" + expr + ")";
        case "month" -> "toStartOfMonth(" + expr + ")";
        case "quarter" -> "toStartOfQuarter(" + expr + ")";
        case "year" -> "toStartOfYear(" + expr + ")";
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

  /** The calendar day of a timestamp expression. */
  public String day(String expr) {
    return switch (this) {
      // ClickHouse's CAST fails on NULL unless the target is Nullable; toDate keeps it.
      case CLICKHOUSE -> "toDate(" + expr + ")";
      // A DATE of Oracle has a time of day, which a cast keeps.
      case ORACLE -> "TRUNC(" + expr + ")";
      default -> "CAST(" + expr + " AS DATE)";
    };
  }

  /** Whether a DATE column may hold a time of day. */
  boolean datesHaveTime() {
    return this == ORACLE;
  }

  /** The most values a list after IN may have. */
  int listLimit() {
    return this == ORACLE ? 1000 : Integer.MAX_VALUE;
  }

  /**
   * The placeholder of a bound date. The ClickHouse driver sends dates as text, which a timestamp
   * column cannot be compared with.
   */
  String dateParam() {
    return this == CLICKHOUSE ? "CAST(? AS Date)" : "?";
  }

  /**
   * NULL standing in for a dimension on the total row.
   *
   * @param column the dimension's column in the rows named {@code m}
   */
  String nullText(String column) {
    return switch (this) {
      case CLICKHOUSE -> "NULL";
      // UNION refuses a text above a number or a national text, so NULL needs the column's type.
      case ORACLE -> "(SELECT MAX(m." + column + ") FROM m WHERE 1 = 0)";
      default -> "CAST(NULL AS VARCHAR(255))";
    };
  }

  /** NULL standing in for the period on the total row. */
  String nullDate() {
    return this == CLICKHOUSE ? "NULL" : "CAST(NULL AS DATE)";
  }

  /** Whether ORDER BY must repeat the expression because a name there means the source column. */
  boolean ordersByExpression() {
    return this == CLICKHOUSE;
  }

  /** ORDER BY and row limit ending a select; {@code order} may be empty. */
  String page(String order, int limit) {
    if (this == SQLSERVER) {
      return " ORDER BY "
          + (order.isEmpty() ? "(SELECT NULL)" : order)
          + " OFFSET 0 ROWS FETCH NEXT "
          + limit
          + " ROWS ONLY";
    }
    return (order.isEmpty() ? "" : " ORDER BY " + order)
        + (this == ORACLE ? " FETCH FIRST " + limit + " ROWS ONLY" : " LIMIT " + limit);
  }

  /** The aggregate function's name with the opening parenthesis. */
  String aggregate(AggFunction fn) {
    // SQL Server's COUNT stops at two billion.
    String count = this == SQLSERVER ? "COUNT_BIG(" : "COUNT(";
    return switch (fn) {
      case COUNT -> count;
      case COUNT_DISTINCT -> count + "DISTINCT ";
      default -> fn.name() + "(";
    };
  }

  /**
   * The type a value is converted to before it is aggregated, or empty. In SQL Server the sum of
   * integers overflows, their average is cut to an integer and bits cannot be summed at all.
   */
  String widen(AggFunction fn, DatasetField field) {
    boolean needed =
        this == SQLSERVER
            && (fn == AggFunction.SUM || fn == AggFunction.AVG)
            && (field.calculated()
                || !SUMMABLE.matcher(field.dataType().toUpperCase(Locale.ROOT)).matches());
    return needed ? "DECIMAL(38, 10)" : "";
  }
}
