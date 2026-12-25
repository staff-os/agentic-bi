package io.staffos.query.compile.dialect;

/** StarRocks / Doris 查询编译方言。 */
public final class StarRocksQueryDialect extends QueryDialect {
    public StarRocksQueryDialect() {
        super("DOUBLE");
    }

    @Override
    protected String quote(String name) {
        return "`" + name + "`";
    }
}
