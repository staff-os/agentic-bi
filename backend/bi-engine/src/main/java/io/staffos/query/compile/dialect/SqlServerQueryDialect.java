package io.staffos.query.compile.dialect;

import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.AggFunction;
import java.util.Locale;
import java.util.regex.Pattern;

/** SQL Server 查询编译方言。 */
public final class SqlServerQueryDialect extends QueryDialect {
    private static final Pattern SUMMABLE = Pattern.compile("(DECIMAL|NUMERIC|FLOAT|REAL).*");

    public SqlServerQueryDialect() {
        super("FLOAT");
    }

    @Override
    protected String period(String expr, String grain) {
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
    public String page(String order, int limit) {
        return " ORDER BY "
                + (order.isEmpty() ? "(SELECT NULL)" : order)
                + " OFFSET 0 ROWS FETCH NEXT "
                + limit
                + " ROWS ONLY";
    }

    @Override
    protected String count() {
        return "COUNT_BIG(";
    }

    // 整数求和可能溢出，平均值会丢失小数，位字段不能直接求和。
    @Override
    public String widen(AggFunction fn, DatasetField field) {
        boolean needed =
                (fn == AggFunction.SUM || fn == AggFunction.AVG)
                        && (field.calculated()
                                || !SUMMABLE.matcher(field.dataType().toUpperCase(Locale.ROOT))
                                        .matches());
        return needed ? "DECIMAL(38, 10)" : "";
    }

    @Override
    protected String quote(String name) {
        return "[" + name + "]";
    }
}
