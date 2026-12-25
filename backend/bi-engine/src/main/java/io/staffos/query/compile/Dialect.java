package io.staffos.query.compile;

import io.staffos.dialect.DialectId;
import io.staffos.query.compile.dialect.ClickHouseQueryDialect;
import io.staffos.query.compile.dialect.H2QueryDialect;
import io.staffos.query.compile.dialect.MySqlQueryDialect;
import io.staffos.query.compile.dialect.OracleQueryDialect;
import io.staffos.query.compile.dialect.PostgresQueryDialect;
import io.staffos.query.compile.dialect.QueryDialect;
import io.staffos.query.compile.dialect.SqlServerQueryDialect;
import io.staffos.query.compile.dialect.StarRocksQueryDialect;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.AggFunction;

/** 保留既有编译入口及已编译查询中的枚举值。 */
public enum Dialect {
    H2(new H2QueryDialect()),
    POSTGRES(new PostgresQueryDialect()),
    STARROCKS(new StarRocksQueryDialect()),
    MYSQL(new MySqlQueryDialect()),
    SQLSERVER(new SqlServerQueryDialect()),
    ORACLE(new OracleQueryDialect()),
    CLICKHOUSE(new ClickHouseQueryDialect());

    private final QueryDialect renderer;

    Dialect(QueryDialect renderer) {
        this.renderer = renderer;
    }

    public static Dialect of(String name) {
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

    public String doubleType() {
        return renderer.doubleType();
    }

    public String bucket(String expr, String grain) {
        return renderer.bucket(expr, grain);
    }

    public String day(String expr) {
        return renderer.day(expr);
    }

    /** 按方言引用表名或列名。 */
    public String identifier(String name) {
        return renderer.identifier(name);
    }

    String dateParam() {
        return renderer.dateParam();
    }

    /** 总计行中代替维度的空值。column 是该维度在明细行 {@code m} 中的列名。 */
    String nullText(String column) {
        return renderer.nullText(column);
    }

    /** DATE 列是否可能带有时分秒。 */
    boolean datesHaveTime() {
        return renderer.datesHaveTime();
    }

    /** IN 列表最多包含的取值数。 */
    int listLimit() {
        return renderer.listLimit();
    }

    String nullDate() {
        return renderer.nullDate();
    }

    boolean ordersByExpression() {
        return renderer.ordersByExpression();
    }

    String page(String order, int limit) {
        return renderer.page(order, limit);
    }

    String aggregate(AggFunction fn) {
        return renderer.aggregate(fn);
    }

    String widen(AggFunction fn, DatasetField field) {
        return renderer.widen(fn, field);
    }
}
