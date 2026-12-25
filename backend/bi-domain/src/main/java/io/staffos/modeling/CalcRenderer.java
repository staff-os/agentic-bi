package io.staffos.modeling;

import io.staffos.dialect.DialectId;
import io.staffos.dialect.SqlText;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;

/** 计算字段的通用 SQL 写法。类型检查与表达式解析留在 CalcSql。 */
class CalcRenderer {
    private static final String DECIMAL = "DECIMAL(38, 10)";
    private static final CalcRenderer H2 = new CalcRenderer(SqlText.STANDARD);
    private static final CalcRenderer POSTGRES = new Postgres();
    private static final CalcRenderer MYSQL = new MySql(DECIMAL);
    private static final CalcRenderer STARROCKS = new MySql("DOUBLE");
    private static final CalcRenderer CLICKHOUSE = new ClickHouse();
    private static final CalcRenderer SQLSERVER = new SqlServer();
    private static final CalcRenderer ORACLE = new Oracle();
    private final SqlText literals;

    private CalcRenderer(SqlText literals) {
        this.literals = literals;
    }

    static CalcRenderer of(String name) {
        return switch (DialectId.fromName(name)) {
            case H2 -> H2;
            case POSTGRES -> POSTGRES;
            case STARROCKS -> STARROCKS;
            case MYSQL -> MYSQL;
            case SQLSERVER -> SQLSERVER;
            case ORACLE -> ORACLE;
            case CLICKHOUSE -> CLICKHOUSE;
        };
    }

    String literal(String value) {
        return literals.quote(value);
    }

    String constant(boolean value) {
        return value ? "TRUE" : "FALSE";
    }

    String column(String sql, String dataType, CalcSql.Type type) {
        return sql;
    }

    String flag(String condition) {
        return condition;
    }

    String condition(String flag) {
        return flag;
    }

    String unknown() {
        return "NULL";
    }

    String flagText(String condition) {
        return condition;
    }

    String number(String sql) {
        return sql;
    }

    String dateText(String sql) {
        return sql;
    }

    String text(String sql, CalcSql.Type type) {
        return "CAST(" + sql + " AS VARCHAR)";
    }

    String concatArgument(String sql, CalcSql.Type type) {
        if (type == CalcSql.Type.TEXT) {
            return sql;
        }
        return text(type == CalcSql.Type.BOOL ? flag(sql) : sql, type);
    }

    String concat(List<String> parts) {
        return "CONCAT(" + joined(parts) + ")";
    }

    String divide(String l, String r) {
        return castDivide(l, r, "DOUBLE PRECISION");
    }

    static String castDivide(String l, String r, String type) {
        return "(CAST(" + l + " AS " + type + ") / NULLIF(" + r + ", 0))";
    }

    String modulo(String l, String r) {
        return "MOD(" + l + ", NULLIF(" + r + ", 0))";
    }

    String round(String value, String digits) {
        return "ROUND(" + value + ", " + digits + ")";
    }

    String numeric(String function, String value) {
        return function + "(" + value + ")";
    }

    String extreme(String function, List<String> values) {
        return function + "(" + String.join(", ", values) + ")";
    }

    String textFunction(String function, String value) {
        return function + "(" + value + ")";
    }

    String length(String value) {
        return "LENGTH(" + value + ")";
    }

    String slice(String function, List<String> args) {
        return function + "(" + String.join(", ", args) + ")";
    }

    String datePart(String part, String expr) {
        return "CAST(EXTRACT(" + part + " FROM " + expr + ") AS INTEGER)";
    }

    String dateDiff(String end, String start) {
        return "DATEDIFF('DAY', " + start + ", " + end + ")";
    }

    String limit(int rows) {
        return " LIMIT " + rows;
    }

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

    private static final class Postgres extends CalcRenderer {
        Postgres() {
            super(SqlText.STANDARD);
        }

        @Override
        String concatArgument(String sql, CalcSql.Type type) {
            return sql;
        }

        @Override
        String dateDiff(String end, String start) {
            return "(CAST(" + end + " AS DATE) - CAST(" + start + " AS DATE))";
        }
    }

    private static final class MySql extends CalcRenderer {
        private final String divisionType;

        MySql(String divisionType) {
            super(SqlText.BACKSLASH);
            this.divisionType = divisionType;
        }

        @Override
        String divide(String l, String r) {
            return castDivide(l, r, divisionType);
        }

        @Override
        String text(String sql, CalcSql.Type type) {
            return "CAST(" + sql + " AS CHAR)";
        }

        @Override
        String length(String value) {
            return "CHAR_LENGTH(" + value + ")";
        }

        @Override
        String datePart(String part, String expr) {
            return part + "(" + expr + ")";
        }

        @Override
        String dateDiff(String end, String start) {
            return "DATEDIFF(" + end + ", " + start + ")";
        }
    }

    // SQL Server、Oracle 和 ClickHouse 需要显式处理布尔分组、空值比较和截取位置。
    private abstract static class ExplicitConversions extends CalcRenderer {
        ExplicitConversions(SqlText literals) {
            super(literals);
        }

        @Override
        String flagText(String condition) {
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

        @Override
        String extreme(String function, List<String> values) {
            String op = "GREATEST".equals(function) ? " >= " : " <= ";
            StringBuilder sb = new StringBuilder("CASE");
            for (int i = 0; i < values.size(); i++) {
                String v = values.get(i);
                sb.append(" WHEN ").append(v).append(" IS NOT NULL");
                for (int j = 0; j < values.size(); j++) {
                    if (j != i) {
                        String w = values.get(j);
                        sb.append(" AND (")
                                .append(w)
                                .append(" IS NULL OR ")
                                .append(v)
                                .append(op)
                                .append(w);
                        sb.append(')');
                    }
                }
                sb.append(" THEN ").append(v);
            }
            return sb.append(" END").toString();
        }

        abstract String position(String sql);

        List<String> positions(List<String> args) {
            List<String> a = new ArrayList<>(args);
            for (int i = 1; i < a.size(); i++) {
                if (!a.get(i).chars().allMatch(Character::isDigit)) {
                    a.set(i, position(a.get(i)));
                }
            }
            return a;
        }
    }

    // SQL Server 和 Oracle 没有布尔值，条件不能直接作为列或参与比较。
    private abstract static class WithoutBooleans extends ExplicitConversions {
        WithoutBooleans(SqlText literals) {
            super(literals);
        }

        @Override
        String constant(boolean value) {
            return value ? "(1 = 1)" : "(1 = 0)";
        }

        // 条件作为值时须保留未知值，不能把 NULL 转成 0。
        @Override
        String flag(String condition) {
            return "CASE WHEN " + condition + " THEN 1 WHEN NOT " + condition + " THEN 0 END";
        }

        @Override
        String condition(String flag) {
            return "(" + flag + " = 1)";
        }

        @Override
        String unknown() {
            return "(NULL = 1)";
        }
    }

    private static final class Oracle extends WithoutBooleans {
        // 不指定格式时，0.5 会写成 .5。
        private static final String NUMBER_FORMAT =
                "'FM" + "9".repeat(27) + "0.9999999999', 'NLS_NUMERIC_CHARACTERS=''.,'''";

        Oracle() {
            super(SqlText.STANDARD);
        }

        // 国家字符集文本不能与普通文本出现在同一个 CASE 或列表中。
        @Override
        String column(String sql, String dataType, CalcSql.Type type) {
            String t = dataType == null ? "" : dataType.toUpperCase(Locale.ROOT);
            return type == CalcSql.Type.TEXT && (t.startsWith("N") || "CLOB".equals(t))
                    ? "TO_CHAR(" + sql + ")"
                    : sql;
        }

        // 没有时分秒的文本按零点读取。
        @Override
        String dateText(String sql) {
            return "TO_DATE(" + sql + " DEFAULT NULL ON CONVERSION ERROR, 'YYYY-MM-DD HH24:MI:SS')";
        }

        @Override
        String text(String sql, CalcSql.Type type) {
            return switch (type) {
                case NUMBER -> "RTRIM(TO_CHAR(" + sql + ", " + NUMBER_FORMAT + "), '.')";
                case DATE -> "TO_CHAR(" + sql + ", 'YYYY-MM-DD HH24:MI:SS')";
                default -> "TO_CHAR(" + sql + ")";
            };
        }

        // CONCAT 只接受两个参数。
        @Override
        String concat(List<String> parts) {
            return "(" + String.join(" || ", parts) + ")";
        }

        @Override
        String divide(String l, String r) {
            return "(" + l + " / NULLIF(" + r + ", 0))";
        }

        @Override
        String position(String sql) {
            return sql;
        }

        @Override
        String slice(String function, List<String> args) {
            String value = args.get(0);
            String n = args.get(1);
            return switch (function) {
                case "LEFT" -> "SUBSTR(" + value + ", 1, " + n + ")";
                case "RIGHT" ->
                        "SUBSTR(" + value + ", GREATEST(LENGTH(" + value + ") - " + n + ", 0) + 1)";
                default -> super.slice(function, args);
            };
        }

        @Override
        String datePart(String part, String expr) {
            return "QUARTER".equals(part)
                    ? "TO_NUMBER(TO_CHAR(" + expr + ", 'Q'))"
                    : "EXTRACT(" + part + " FROM " + expr + ")";
        }

        @Override
        String dateDiff(String end, String start) {
            return "(TRUNC(" + end + ") - TRUNC(" + start + "))";
        }

        @Override
        String limit(int rows) {
            return " FETCH FIRST " + rows + " ROWS ONLY";
        }
    }

    private static final class SqlServer extends WithoutBooleans {
        private static final Set<String> SMALL_INTEGERS = Set.of("INT", "SMALLINT", "TINYINT");
        private static final Set<String> SQLSERVER_TEXT =
                Set.of("CHAR", "VARCHAR", "NCHAR", "NVARCHAR", "SYSNAME");

        SqlServer() {
            super(SqlText.UNICODE);
        }

        @Override
        String column(String sql, String dataType, CalcSql.Type type) {
            String t = dataType == null ? "" : dataType.toUpperCase(Locale.ROOT);

            if (type == CalcSql.Type.BOOL) {
                return "(" + sql + " = 1)";
            }
            if (type == CalcSql.Type.NUMBER && SMALL_INTEGERS.contains(t)) {
                // 两个整型列相乘前先扩宽，防止溢出。
                return "CAST(" + sql + " AS BIGINT)";
            }
            if (type == CalcSql.Type.TEXT && !SQLSERVER_TEXT.contains(t.replaceAll("\\(.*", ""))) {
                return "CAST(" + sql + " AS NVARCHAR(4000))";
            }
            return sql;
        }

        @Override
        String dateText(String sql) {
            return "TRY_CAST(" + sql + " AS DATETIME2)";
        }

        @Override
        String text(String sql, CalcSql.Type type) {
            return switch (type) {
                case NUMBER -> "FORMAT(" + sql + ", 'G', 'en-US')";
                case DATE -> "CONVERT(NVARCHAR(30), " + sql + ", 120)";
                default -> "CAST(" + sql + " AS NVARCHAR(4000))";
            };
        }

        @Override
        String divide(String l, String r) {
            return castDivide(l, r, "FLOAT");
        }

        @Override
        String modulo(String l, String r) {
            return "(CAST("
                    + l
                    + " AS "
                    + DECIMAL
                    + ") % NULLIF(CAST("
                    + r
                    + " AS "
                    + DECIMAL
                    + "), 0))";
        }

        @Override
        String numeric(String function, String value) {
            return super.numeric("CEIL".equals(function) ? "CEILING" : function, value);
        }

        @Override
        String textFunction(String function, String value) {
            return "TRIM".equals(function)
                    ? "LTRIM(RTRIM(" + value + "))"
                    : super.textFunction(function, value);
        }

        @Override
        String length(String value) {
            return "(LEN(" + value + " + N'_') - 1)";
        }

        @Override
        String position(String sql) {
            return "CAST(" + sql + " AS INT)";
        }

        @Override
        String slice(String function, List<String> args) {
            List<String> a = positions(args);

            if ("SUBSTR".equals(function) && a.size() == 2) {
                a.add("4000");
            }
            return ("SUBSTR".equals(function) ? "SUBSTRING" : function)
                    + "("
                    + String.join(", ", a)
                    + ")";
        }

        @Override
        String datePart(String part, String expr) {
            return "DATEPART(" + part + ", " + expr + ")";
        }

        @Override
        String dateDiff(String end, String start) {
            return "DATEDIFF(DAY, " + start + ", " + end + ")";
        }

        // 预览通过执行端限制行数。
        @Override
        String limit(int rows) {
            return "";
        }
    }

    private static final class ClickHouse extends ExplicitConversions {
        ClickHouse() {
            super(SqlText.BACKSLASH);
        }

        @Override
        String column(String sql, String dataType, CalcSql.Type type) {
            return type == CalcSql.Type.TEXT && !"STRING".equalsIgnoreCase(dataType)
                    ? "toString(" + sql + ")"
                    : sql;
        }

        @Override
        String number(String sql) {
            return "toFloat64(" + sql + ")";
        }

        @Override
        String dateText(String sql) {
            return "parseDateTimeBestEffortOrNull(" + sql + ")";
        }

        @Override
        String text(String sql, CalcSql.Type type) {
            return "toString(" + sql + ")";
        }

        @Override
        String divide(String l, String r) {
            return "(" + number(l) + " / NULLIF(" + number(r) + ", 0))";
        }

        @Override
        String modulo(String l, String r) {

            String divisor = "NULLIF(" + number(r) + ", 0)";
            return "("
                    + number(l)
                    + " - "
                    + divisor
                    + " * trunc("
                    + number(l)
                    + " / "
                    + divisor
                    + "))";
        }

        // 先用十进制类型舍入，保持与其他数据库一致。
        @Override
        String round(String value, String digits) {
            return "toFloat64(round(toDecimal128(" + value + ", 10), " + digits + "))";
        }

        @Override
        String textFunction(String function, String value) {

            String name =
                    switch (function) {
                        case "UPPER" -> "upperUTF8";
                        case "LOWER" -> "lowerUTF8";
                        default -> "trimBoth";
                    };
            return name + "(" + value + ")";
        }

        @Override
        String length(String value) {
            return "lengthUTF8(" + value + ")";
        }

        @Override
        String position(String sql) {
            return "toInt64(" + sql + ")";
        }

        @Override
        String slice(String function, List<String> args) {
            List<String> a = positions(args);
            String name =
                    switch (function) {
                        case "LEFT" -> "leftUTF8";
                        case "RIGHT" -> "rightUTF8";
                        default -> "substringUTF8";
                    };
            return name + "(" + String.join(", ", a) + ")";
        }

        @Override
        String datePart(String part, String expr) {
            return switch (part) {
                case "YEAR" -> "toYear(" + expr + ")";
                case "QUARTER" -> "toQuarter(" + expr + ")";
                case "MONTH" -> "toMonth(" + expr + ")";
                default -> "toDayOfMonth(" + expr + ")";
            };
        }

        @Override
        String dateDiff(String end, String start) {
            return "dateDiff('day', " + start + ", " + end + ")";
        }
    }
}
