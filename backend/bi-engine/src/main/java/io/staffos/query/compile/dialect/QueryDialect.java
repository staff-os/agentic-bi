package io.staffos.query.compile.dialect;

import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.AggFunction;
import java.util.regex.Pattern;

/** 查询编译方言基类，提供标准 SQL 默认实现。分桶以周一为每周第一天。 */
public abstract class QueryDialect {
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,127}");

    private final String doubleType;

    protected QueryDialect(String doubleType) {
        this.doubleType = doubleType;
    }

    public String doubleType() {
        return doubleType;
    }

    public final String bucket(String expr, String grain) {
        return "day".equals(grain) ? expr : period(expr, grain);
    }

    protected String period(String expr, String grain) {
        return "CAST(DATE_TRUNC('" + grain + "', " + expr + ") AS DATE)";
    }

    public String day(String expr) {
        return "CAST(" + expr + " AS DATE)";
    }

    /** 按方言引用已同步的表名或列名。名称须能不加引号找到，这里再次校验，避免写入未经检查的内容。 */
    public final String identifier(String name) {
        if (!IDENTIFIER.matcher(name).matches()) {
            throw new IllegalArgumentException("Unsafe identifier " + name);
        }
        return quote(name);
    }

    protected String quote(String name) {
        return '"' + name + '"';
    }

    public String dateParam() {
        return "?";
    }

    /** 总计行中代替维度的空值。column 是该维度在明细行 {@code m} 中的列名。 */
    public String nullText(String column) {
        return "CAST(NULL AS VARCHAR(255))";
    }

    /** DATE 列是否可能带有时分秒。 */
    public boolean datesHaveTime() {
        return false;
    }

    /** IN 列表最多包含的取值数。 */
    public int listLimit() {
        return Integer.MAX_VALUE;
    }

    public String nullDate() {
        return "CAST(NULL AS DATE)";
    }

    public boolean ordersByExpression() {
        return false;
    }

    public String page(String order, int limit) {
        return (order.isEmpty() ? "" : " ORDER BY " + order) + " LIMIT " + limit;
    }

    protected String count() {
        return "COUNT(";
    }

    public String aggregate(AggFunction fn) {
        return switch (fn) {
            case COUNT -> count();
            case COUNT_DISTINCT -> count() + "DISTINCT ";
            default -> fn.name() + "(";
        };
    }

    public String widen(AggFunction fn, DatasetField field) {
        return "";
    }
}
