package io.staffos.query.compile;

import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.AggFunction;
import java.util.Locale;
import java.util.regex.Pattern;

/** 查询编译的通用实现。分桶以周一为每周第一天。 */
class QueryDialect {
  private final String doubleType;

  QueryDialect(String doubleType) {
    this.doubleType = doubleType;
  }

  String doubleType() {
    return doubleType;
  }

  final String bucket(String expr, String grain) {
    return "day".equals(grain) ? expr : period(expr, grain);
  }

  String period(String expr, String grain) {
    return "CAST(DATE_TRUNC('" + grain + "', " + expr + ") AS DATE)";
  }

  String day(String expr) {
    return "CAST(" + expr + " AS DATE)";
  }

  String dateParam() {
    return "?";
  }

  String nullText() {
    return "CAST(NULL AS VARCHAR(255))";
  }

  String nullDate() {
    return "CAST(NULL AS DATE)";
  }

  boolean ordersByExpression() {
    return false;
  }

  String page(String order, int limit) {
    return (order.isEmpty() ? "" : " ORDER BY " + order) + " LIMIT " + limit;
  }

  String count() {
    return "COUNT(";
  }

  String aggregate(AggFunction fn) {
    return switch (fn) {
      case COUNT -> count();
      case COUNT_DISTINCT -> count() + "DISTINCT ";
      default -> fn.name() + "(";
    };
  }

  String widen(AggFunction fn, DatasetField field) {
    return "";
  }

  static final class H2 extends QueryDialect {
    H2() {
      super("DOUBLE PRECISION");
    }

    @Override
    String period(String expr, String grain) {
      return super.period(expr, "week".equals(grain) ? "iso_week" : grain);
    }
  }

  static final class MySql extends QueryDialect {
    // MySQL 5.7 不支持直接转为 DOUBLE，也没有 DATE_TRUNC。
    MySql() {
      super("DECIMAL(38, 10)");
    }

    @Override
    String period(String expr, String grain) {
      return switch (grain) {
        case "week" -> "DATE(DATE_SUB(" + expr + ", INTERVAL WEEKDAY(" + expr + ") DAY))";
        case "month" -> "DATE(DATE_FORMAT(" + expr + ", '%Y-%m-01'))";
        case "quarter" ->
            "DATE(MAKEDATE(YEAR(" + expr + "), 1) + INTERVAL (QUARTER(" + expr + ") - 1) QUARTER)";
        case "year" -> "MAKEDATE(YEAR(" + expr + "), 1)";
        default -> throw new IllegalArgumentException("Unsupported grain " + grain);
      };
    }
  }

  static final class ClickHouse extends QueryDialect {
    ClickHouse() {
      super("Nullable(Float64)");
    }

    @Override
    String period(String expr, String grain) {
      return switch (grain) {
        case "week" -> "toMonday(" + expr + ")";
        case "month" -> "toStartOfMonth(" + expr + ")";
        case "quarter" -> "toStartOfQuarter(" + expr + ")";
        case "year" -> "toStartOfYear(" + expr + ")";
        default -> throw new IllegalArgumentException("Unsupported grain " + grain);
      };
    }

    @Override
    String day(String expr) {
      return "toDate(" + expr + ")";
    }

    // 驱动将日期作为文本传输，时间戳比较前要显式转换。
    @Override
    String dateParam() {
      return "CAST(? AS Date)";
    }

    @Override
    String nullText() {
      return "NULL";
    }

    @Override
    String nullDate() {
      return "NULL";
    }

    @Override
    boolean ordersByExpression() {
      return true;
    }
  }

  static final class SqlServer extends QueryDialect {
    private static final Pattern SUMMABLE = Pattern.compile("(DECIMAL|NUMERIC|FLOAT|REAL).*");

    SqlServer() {
      super("FLOAT");
    }

    @Override
    String period(String expr, String grain) {
      String quarter = "(DATEPART(QUARTER, " + expr + ") - 1) * 3 + 1";
      return switch (grain) {
        // 以周一为基准，避免登录语言影响周起始日。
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

    @Override
    String page(String order, int limit) {
      return " ORDER BY "
          + (order.isEmpty() ? "(SELECT NULL)" : order)
          + " OFFSET 0 ROWS FETCH NEXT "
          + limit
          + " ROWS ONLY";
    }

    @Override
    String count() {
      return "COUNT_BIG(";
    }

    // 整数求和可能溢出，平均值会丢失小数，位字段不能直接求和。
    @Override
    String widen(AggFunction fn, DatasetField field) {
      boolean needed =
          (fn == AggFunction.SUM || fn == AggFunction.AVG)
              && (field.calculated()
                  || !SUMMABLE.matcher(field.dataType().toUpperCase(Locale.ROOT)).matches());
      return needed ? "DECIMAL(38, 10)" : "";
    }
  }
}
