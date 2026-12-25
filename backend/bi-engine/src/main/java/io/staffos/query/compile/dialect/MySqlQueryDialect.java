package io.staffos.query.compile.dialect;

/** MySQL 查询编译方言。 */
public final class MySqlQueryDialect extends QueryDialect {
    // MySQL 5.7 不支持直接转为 DOUBLE，也没有 DATE_TRUNC。
    public MySqlQueryDialect() {
        super("DECIMAL(38, 10)");
    }

    @Override
    protected String period(String expr, String grain) {
        return switch (grain) {
            case "week" -> "DATE(DATE_SUB(" + expr + ", INTERVAL WEEKDAY(" + expr + ") DAY))";
            case "month" -> "DATE(DATE_FORMAT(" + expr + ", '%Y-%m-01'))";
            case "quarter" ->
                    "DATE(MAKEDATE(YEAR("
                            + expr
                            + "), 1) + INTERVAL (QUARTER("
                            + expr
                            + ") - 1) QUARTER)";
            case "year" -> "MAKEDATE(YEAR(" + expr + "), 1)";
            default -> throw new IllegalArgumentException("Unsupported grain " + grain);
        };
    }

    @Override
    protected String quote(String name) {
        return "`" + name + "`";
    }
}
