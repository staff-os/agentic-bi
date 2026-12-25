package io.staffos.query.compile.dialect;

/** PostgreSQL 查询编译方言。 */
public final class PostgresQueryDialect extends QueryDialect {
    public PostgresQueryDialect() {
        super("DOUBLE PRECISION");
    }
}
