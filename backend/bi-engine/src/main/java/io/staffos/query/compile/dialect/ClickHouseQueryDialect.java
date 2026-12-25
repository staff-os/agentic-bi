package io.staffos.query.compile.dialect;

/** ClickHouse 查询编译方言。 */
public final class ClickHouseQueryDialect extends QueryDialect {
    public ClickHouseQueryDialect() {
        super("Nullable(Float64)");
    }

    @Override
    protected String period(String expr, String grain) {
        return switch (grain) {
            case "week" -> "toMonday(" + expr + ")";
            case "month" -> "toStartOfMonth(" + expr + ")";
            case "quarter" -> "toStartOfQuarter(" + expr + ")";
            case "year" -> "toStartOfYear(" + expr + ")";
            default -> throw new IllegalArgumentException("Unsupported grain " + grain);
        };
    }

    @Override
    public String day(String expr) {
        return "toDate(" + expr + ")";
    }

    // 驱动将日期作为文本传输，时间戳比较前要显式转换。
    @Override
    public String dateParam() {
        return "CAST(? AS Date)";
    }

    @Override
    public String nullText(String column) {
        return "NULL";
    }

    @Override
    public String nullDate() {
        return "NULL";
    }

    @Override
    public boolean ordersByExpression() {
        return true;
    }
}
