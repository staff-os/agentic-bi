package io.staffos.query.compile.dialect;

import java.util.Locale;

/** Oracle 查询编译方言。 */
public final class OracleQueryDialect extends QueryDialect {
    public OracleQueryDialect() {
        super("NUMBER");
    }

    // IW 固定从周一开始，不受会话地区影响。
    @Override
    protected String period(String expr, String grain) {
        return switch (grain) {
            case "week" -> "TRUNC(" + expr + ", 'IW')";
            case "month" -> "TRUNC(" + expr + ", 'MM')";
            case "quarter" -> "TRUNC(" + expr + ", 'Q')";
            case "year" -> "TRUNC(" + expr + ", 'YYYY')";
            default -> throw new IllegalArgumentException("Unsupported grain " + grain);
        };
    }

    // DATE 带有时分秒，CAST 不会去掉。
    @Override
    public String day(String expr) {
        return "TRUNC(" + expr + ")";
    }

    @Override
    public boolean datesHaveTime() {
        return true;
    }

    @Override
    public int listLimit() {
        return 1000;
    }

    // UNION 不接受文本与数值或国家字符集文本混用，空值须与该列类型一致。
    @Override
    public String nullText(String column) {
        return "(SELECT MAX(m." + column + ") FROM m WHERE 1 = 0)";
    }

    @Override
    public String page(String order, int limit) {
        return (order.isEmpty() ? "" : " ORDER BY " + order)
                + " FETCH FIRST "
                + limit
                + " ROWS ONLY";
    }

    // 不加引号的名称按大写存储。
    @Override
    protected String quote(String name) {
        return super.quote(name.toUpperCase(Locale.ROOT));
    }
}
