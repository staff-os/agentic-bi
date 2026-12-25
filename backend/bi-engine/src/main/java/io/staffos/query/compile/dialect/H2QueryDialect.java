package io.staffos.query.compile.dialect;

/** H2 查询编译方言。 */
public final class H2QueryDialect extends QueryDialect {
    public H2QueryDialect() {
        super("DOUBLE PRECISION");
    }

    @Override
    protected String period(String expr, String grain) {
        return super.period(expr, "week".equals(grain) ? "iso_week" : grain);
    }

    // H2 的大小写折叠由连接参数决定，加引号后可能找不到表。名称已校验，直接使用。
    @Override
    protected String quote(String name) {
        return name;
    }
}
