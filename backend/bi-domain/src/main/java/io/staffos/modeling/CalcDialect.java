package io.staffos.modeling;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;

/**
 * How calculated fields are written for each database.
 *
 * <p>SQL Server and Oracle have no boolean values: a condition cannot be selected or compared, and
 * a bit column is not a condition. Conditions therefore stay conditions, and {@link #flag} turns
 * one into a number where a value is needed.
 *
 * <p>ClickHouse does not define arithmetic between Decimal and Float, and finds no common type for
 * them in CASE. Numbers therefore become Float64 before they are combined.
 */
enum CalcDialect {
  H2,
  POSTGRES,
  MYSQL,
  STARROCKS,
  SQLSERVER,
  ORACLE,
  CLICKHOUSE;

  private static final String DECIMAL = "DECIMAL(38, 10)";

  /** Oracle leaves out the zero of 0.5 unless the format asks for it. */
  private static final String ORACLE_NUMBER =
      "'FM" + "9".repeat(27) + "0.9999999999', 'NLS_NUMERIC_CHARACTERS=''.,'''";

  private static final Set<String> SMALL_INTEGERS = Set.of("INT", "SMALLINT", "TINYINT");
  private static final Set<String> SQLSERVER_TEXT =
      Set.of("CHAR", "VARCHAR", "NCHAR", "NVARCHAR", "SYSNAME");

  /** The dialect of a semantic dialect name; unknown names are written like H2. */
  static CalcDialect of(String name) {
    for (CalcDialect d : values()) {
      if (d.name().equalsIgnoreCase(name)) {
        return d;
      }
    }
    return H2;
  }

  private boolean mysqlLike() {
    return this == MYSQL || this == STARROCKS;
  }

  /** Conditions are not values. */
  private boolean withoutBooleans() {
    return this == SQLSERVER || this == ORACLE;
  }

  // ------------------------------------------------------------------ values

  String literal(String value) {
    String v = value.replace("'", "''");
    if (mysqlLike() || this == CLICKHOUSE) {
      v = v.replace("\\", "\\\\");
    }
    return (this == SQLSERVER ? "N'" : "'") + v + "'";
  }

  /** A true or false condition. */
  String constant(boolean value) {
    if (withoutBooleans()) {
      return value ? "(1 = 1)" : "(1 = 0)";
    }
    return value ? "TRUE" : "FALSE";
  }

  /** A column as an operand of the given type. */
  String column(String sql, String dataType, CalcSql.Type type) {
    String t = dataType == null ? "" : dataType.toUpperCase(Locale.ROOT);
    if (this == SQLSERVER) {
      if (type == CalcSql.Type.BOOL) {
        return "(" + sql + " = 1)";
      }
      if (type == CalcSql.Type.NUMBER && SMALL_INTEGERS.contains(t)) {
        // Products of two INT columns overflow long before they look large.
        return "CAST(" + sql + " AS BIGINT)";
      }
      if (type == CalcSql.Type.TEXT && !SQLSERVER_TEXT.contains(t.replaceAll("\\(.*", ""))) {
        return "CAST(" + sql + " AS NVARCHAR(4000))";
      }
    }
    if (this == ORACLE && type == CalcSql.Type.TEXT && (t.startsWith("N") || "CLOB".equals(t))) {
      // National texts and ordinary ones cannot meet in one CASE or list.
      return "TO_CHAR(" + sql + ")";
    }
    if (this == CLICKHOUSE && type == CalcSql.Type.TEXT && !"STRING".equals(t)) {
      // Enum, FixedString, UUID and the like are not accepted by text functions.
      return "toString(" + sql + ")";
    }
    return sql;
  }

  /** A condition where a value is needed. */
  String flag(String condition) {
    return withoutBooleans()
        ? "CASE WHEN " + condition + " THEN 1 WHEN NOT " + condition + " THEN 0 END"
        : condition;
  }

  /** A value made of {@link #flag}s where a condition is needed. */
  String condition(String flag) {
    return withoutBooleans() ? "(" + flag + " = 1)" : flag;
  }

  /** An unknown condition. */
  String unknown() {
    return withoutBooleans() ? "(NULL = 1)" : "NULL";
  }

  /** A condition written as the text {@code true} or {@code false}, to be listed in groups. */
  String flagText(String condition) {
    if (!withoutBooleans() && this != CLICKHOUSE) {
      return condition;
    }
    return "CASE WHEN "
        + condition
        + " THEN "
        + literal("true")
        + " WHEN NOT "
        + condition
        + " THEN "
        + literal("false")
        + " END";
  }

  /** A number that is combined with others. */
  String number(String sql) {
    return this == CLICKHOUSE ? "toFloat64(" + sql + ")" : sql;
  }

  /** A text compared with a date. */
  String dateText(String sql) {
    return switch (this) {
      // The order of day and month in a DATETIME text depends on the login's language.
      case SQLSERVER -> "TRY_CAST(" + sql + " AS DATETIME2)";
      // A text without a time of day is read as midnight.
      case ORACLE ->
          "TO_DATE(" + sql + " DEFAULT NULL ON CONVERSION ERROR, 'YYYY-MM-DD HH24:MI:SS')";
      case CLICKHOUSE -> "parseDateTimeBestEffortOrNull(" + sql + ")";
      default -> sql;
    };
  }

  /** Text of a value that is not text. */
  String text(String sql, CalcSql.Type type) {
    return switch (this) {
      case H2, POSTGRES -> "CAST(" + sql + " AS VARCHAR)";
      case MYSQL, STARROCKS -> "CAST(" + sql + " AS CHAR)";
      case CLICKHOUSE -> "toString(" + sql + ")";
      case ORACLE ->
          switch (type) {
            case NUMBER -> "RTRIM(TO_CHAR(" + sql + ", " + ORACLE_NUMBER + "), '.')";
            case DATE -> "TO_CHAR(" + sql + ", 'YYYY-MM-DD HH24:MI:SS')";
            default -> "TO_CHAR(" + sql + ")";
          };
      case SQLSERVER ->
          switch (type) {
            // A plain cast shortens FLOAT to six digits and names months in the login's language.
            case NUMBER -> "FORMAT(" + sql + ", 'G', 'en-US')";
            case DATE -> "CONVERT(NVARCHAR(30), " + sql + ", 120)";
            default -> "CAST(" + sql + " AS NVARCHAR(4000))";
          };
    };
  }

  // ------------------------------------------------------------------ arithmetic

  String divide(String l, String r) {
    return switch (this) {
      case MYSQL -> "(CAST(" + l + " AS " + DECIMAL + ") / NULLIF(" + r + ", 0))";
      case STARROCKS -> "(CAST(" + l + " AS DOUBLE) / NULLIF(" + r + ", 0))";
      case SQLSERVER -> "(CAST(" + l + " AS FLOAT) / NULLIF(" + r + ", 0))";
      case ORACLE -> "(" + l + " / NULLIF(" + r + ", 0))";
      case CLICKHOUSE -> "(" + number(l) + " / NULLIF(" + number(r) + ", 0))";
      default -> "(CAST(" + l + " AS DOUBLE PRECISION) / NULLIF(" + r + ", 0))";
    };
  }

  String modulo(String l, String r) {
    return switch (this) {
      // The % operator does not take FLOAT.
      case SQLSERVER ->
          "(CAST(" + l + " AS " + DECIMAL + ") % NULLIF(CAST(" + r + " AS " + DECIMAL + "), 0))";
      // Depending on the version, % drops the decimals of its operands.
      case CLICKHOUSE -> {
        String divisor = "NULLIF(" + number(r) + ", 0)";
        yield "(" + number(l) + " - " + divisor + " * trunc(" + number(l) + " / " + divisor + "))";
      }
      default -> "MOD(" + l + ", NULLIF(" + r + ", 0))";
    };
  }

  String round(String value, String digits) {
    // ClickHouse rounds a Float half to even, a Decimal half up as the other databases do.
    return this == CLICKHOUSE
        ? "toFloat64(round(toDecimal128(" + value + ", 10), " + digits + "))"
        : "ROUND(" + value + ", " + digits + ")";
  }

  /** ABS, FLOOR and CEIL. */
  String numeric(String function, String value) {
    String name = this == SQLSERVER && "CEIL".equals(function) ? "CEILING" : function;
    return name + "(" + value + ")";
  }

  /** GREATEST and LEAST. Older servers lack them or answer NULL when one value is NULL. */
  String extreme(String function, List<String> values) {
    if (this != SQLSERVER && this != ORACLE && this != CLICKHOUSE) {
      return function + "(" + String.join(", ", values) + ")";
    }
    String op = "GREATEST".equals(function) ? " >= " : " <= ";
    StringBuilder sb = new StringBuilder("CASE");
    for (int i = 0; i < values.size(); i++) {
      String v = values.get(i);
      sb.append(" WHEN ").append(v).append(" IS NOT NULL");
      for (int j = 0; j < values.size(); j++) {
        if (j != i) {
          String w = values.get(j);
          sb.append(" AND (").append(w).append(" IS NULL OR ").append(v).append(op).append(w);
          sb.append(')');
        }
      }
      sb.append(" THEN ").append(v);
    }
    return sb.append(" END").toString();
  }

  // ------------------------------------------------------------------ text

  /** UPPER, LOWER and TRIM. */
  String textFunction(String function, String value) {
    if (this == CLICKHOUSE) {
      String name =
          switch (function) {
            case "UPPER" -> "upperUTF8";
            case "LOWER" -> "lowerUTF8";
            default -> "trimBoth";
          };
      return name + "(" + value + ")";
    }
    if (this == SQLSERVER && "TRIM".equals(function)) {
      return "LTRIM(RTRIM(" + value + "))";
    }
    return function + "(" + value + ")";
  }

  /** Texts one after the other; Oracle's CONCAT takes only two. */
  String concat(List<String> parts) {
    return this == ORACLE
        ? "(" + String.join(" || ", parts) + ")"
        : "CONCAT(" + joined(parts) + ")";
  }

  /** Length in characters. */
  String length(String value) {
    return switch (this) {
      case MYSQL, STARROCKS -> "CHAR_LENGTH(" + value + ")";
      // LEN leaves out trailing spaces.
      case SQLSERVER -> "(LEN(" + value + " + N'_') - 1)";
      case CLICKHOUSE -> "lengthUTF8(" + value + ")";
      default -> "LENGTH(" + value + ")";
    };
  }

  /** SUBSTR, LEFT and RIGHT; {@code args} holds the text, then positions. */
  String slice(String function, List<String> args) {
    List<String> a = new ArrayList<>(args);
    if (this == ORACLE && !"SUBSTR".equals(function)) {
      String value = a.get(0);
      String n = a.get(1);
      return "LEFT".equals(function)
          ? "SUBSTR(" + value + ", 1, " + n + ")"
          : "SUBSTR(" + value + ", GREATEST(LENGTH(" + value + ") - " + n + ", 0) + 1)";
    }
    if (this != SQLSERVER && this != CLICKHOUSE) {
      return function + "(" + String.join(", ", a) + ")";
    }
    for (int i = 1; i < a.size(); i++) {
      if (!a.get(i).chars().allMatch(Character::isDigit)) {
        a.set(i, this == SQLSERVER ? "CAST(" + a.get(i) + " AS INT)" : "toInt64(" + a.get(i) + ")");
      }
    }
    if (this == SQLSERVER) {
      if ("SUBSTR".equals(function) && a.size() == 2) {
        a.add("4000");
      }
      return ("SUBSTR".equals(function) ? "SUBSTRING" : function)
          + "("
          + String.join(", ", a)
          + ")";
    }
    String name =
        switch (function) {
          case "LEFT" -> "leftUTF8";
          case "RIGHT" -> "rightUTF8";
          default -> "substringUTF8";
        };
    return name + "(" + String.join(", ", a) + ")";
  }

  // ------------------------------------------------------------------ dates

  String datePart(String part, String expr) {
    return switch (this) {
      case MYSQL, STARROCKS -> part + "(" + expr + ")";
      case SQLSERVER -> "DATEPART(" + part + ", " + expr + ")";
      case ORACLE ->
          "QUARTER".equals(part)
              ? "TO_NUMBER(TO_CHAR(" + expr + ", 'Q'))"
              : "EXTRACT(" + part + " FROM " + expr + ")";
      case CLICKHOUSE ->
          switch (part) {
            case "YEAR" -> "toYear(" + expr + ")";
            case "QUARTER" -> "toQuarter(" + expr + ")";
            case "MONTH" -> "toMonth(" + expr + ")";
            default -> "toDayOfMonth(" + expr + ")";
          };
      default -> "CAST(EXTRACT(" + part + " FROM " + expr + ") AS INTEGER)";
    };
  }

  /** Days from {@code start} to {@code end}. */
  String dateDiff(String end, String start) {
    return switch (this) {
      case MYSQL, STARROCKS -> "DATEDIFF(" + end + ", " + start + ")";
      case POSTGRES -> "(CAST(" + end + " AS DATE) - CAST(" + start + " AS DATE))";
      case ORACLE -> "(TRUNC(" + end + ") - TRUNC(" + start + "))";
      case SQLSERVER -> "DATEDIFF(DAY, " + start + ", " + end + ")";
      case CLICKHOUSE -> "dateDiff('day', " + start + ", " + end + ")";
      case H2 -> "DATEDIFF('DAY', " + start + ", " + end + ")";
    };
  }

  // ------------------------------------------------------------------ helpers

  /** A list of numbers holding a fraction, which ClickHouse cannot match against a Decimal. */
  static boolean fractional(String literal) {
    try {
      return new BigDecimal(literal).stripTrailingZeros().scale() > 0;
    } catch (NumberFormatException e) {
      return true;
    }
  }

  static String joined(List<String> parts) {
    StringJoiner j = new StringJoiner(", ");
    parts.forEach(j::add);
    return j.toString();
  }

  /** The end of a statement that only needs its first rows; the caller caps the rows as well. */
  String limit(int rows) {
    return switch (this) {
      case SQLSERVER -> "";
      case ORACLE -> " FETCH FIRST " + rows + " ROWS ONLY";
      default -> " LIMIT " + rows;
    };
  }
}
