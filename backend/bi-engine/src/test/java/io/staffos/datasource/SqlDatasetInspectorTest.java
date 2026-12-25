package io.staffos.datasource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.datasource.jdbc.SqlDatasetInspector;
import io.staffos.datasource.jdbc.TableProfiler;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class SqlDatasetInspectorTest {
    private static final List<TableMeta> SYNCED =
            List.of(
                    new TableMeta(
                            "PUBLIC",
                            "fct_orders",
                            "TABLE",
                            null,
                            List.of(
                                    new TableMeta.Column("dt", "DATE", false, true, null),
                                    new TableMeta.Column(
                                            "region_code", "VARCHAR", false, false, null),
                                    new TableMeta.Column("amount", "DECIMAL", true, false, null))),
                    new TableMeta(
                            "PUBLIC",
                            "dim_region",
                            "TABLE",
                            null,
                            List.of(
                                    new TableMeta.Column(
                                            "region_code", "VARCHAR", false, true, null),
                                    new TableMeta.Column(
                                            "region_name", "VARCHAR", false, false, null))));

    @Test
    void acceptsSelectWithCteAndUnionOverSyncedTables() {
        List<String> refs =
                SqlDatasetInspector.validateSyntaxAndTables(
                        "WITH base AS (SELECT dt, region_code, amount FROM fct_orders WHERE amount"
                            + " > 0) SELECT dt, region_code, SUM(amount) AS total_amount FROM base"
                            + " GROUP BY dt, region_code",
                        SYNCED);
        assertThat(refs).containsExactly("fct_orders");

        List<String> unionRefs =
                SqlDatasetInspector.validateSyntaxAndTables(
                        "SELECT region_code FROM fct_orders UNION ALL SELECT region_code FROM"
                                + " PUBLIC.dim_region",
                        SYNCED);
        assertThat(unionRefs).containsExactly("fct_orders", "PUBLIC.dim_region");
    }

    @Test
    void rejectsDmlDdlSemicolonsUnregisteredTablesAndLocks() {
        assertThatThrownBy(() -> SqlDatasetInspector.validateSyntaxAndTables("   ", SYNCED))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("请填写 SQL");

        assertThatThrownBy(() ->
                        SqlDatasetInspector.validateSyntaxAndTables(
                                "DELETE FROM fct_orders", SYNCED))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("只读 SELECT");

        assertThatThrownBy(() ->
                        SqlDatasetInspector.validateSyntaxAndTables(
                                "SELECT * FROM fct_orders; DROP TABLE fct_orders", SYNCED))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("分号");

        assertThatThrownBy(() ->
                        SqlDatasetInspector.validateSyntaxAndTables(
                                "SELECT * FROM fct_orders FOR UPDATE", SYNCED))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("FOR UPDATE");

        assertThatThrownBy(() ->
                        SqlDatasetInspector.validateSyntaxAndTables(
                                "SELECT * INTO tmp_tbl FROM fct_orders", SYNCED))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("INTO");

        assertThatThrownBy(() ->
                        SqlDatasetInspector.validateSyntaxAndTables(
                                "SELECT * FROM information_schema.tables", SYNCED))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("不在该数据源已同步的元数据中");
    }

    @Test
    void inspectsColumnsSampleRowsAndJoinOverRealH2Connection() throws Exception {
        String url =
                "jdbc:h2:mem:sql_ds_inspector_"
                        + System.nanoTime()
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE";
        try (Connection c = DriverManager.getConnection(url, "sa", "");
                Statement st = c.createStatement()) {
            st.execute(
                    "CREATE TABLE fct_orders (dt DATE, region_code VARCHAR(16), amount"
                            + " DECIMAL(10,2))");
            st.execute(
                    "CREATE TABLE dim_region (region_code VARCHAR(16), region_name VARCHAR(32))");
            st.execute(
                    "INSERT INTO fct_orders VALUES ('2026-12-01', 'SH', 100.50), ('2026-12-01',"
                            + " 'SH', 49.50), ('2026-12-02', 'GZ', 80.00)");
            st.execute("INSERT INTO dim_region VALUES ('SH', '华东'), ('GZ', '华南')");

            String sql =
                    "SELECT dt, region_code, SUM(amount) AS total_amount "
                            + "FROM fct_orders GROUP BY dt, region_code";
            SqlDatasetCheck check = SqlDatasetInspector.inspect(c, sql, SYNCED, DataSourceType.H2);
            assertThat(check.columns())
                    .extracting(TableMeta.Column::name)
                    .containsExactly("dt", "region_code", "total_amount");
            assertThat(check.rows()).hasSize(2);
            assertThat(check.referencedTables()).containsExactly("fct_orders");

            JoinCheck jc =
                    TableProfiler.checkJoinSql(
                            c,
                            sql,
                            "dim_region",
                            List.of("region_code"),
                            List.of("region_code"),
                            100,
                            Duration.ofSeconds(10));
            assertThat(jc.completed()).isTrue();
            assertThat(jc.lookupUnique()).isTrue();
            assertThat(jc.matchedRows()).isEqualTo(2);

            // Unnamed expression column must be rejected
            assertThatThrownBy(() ->
                            SqlDatasetInspector.inspect(
                                    c,
                                    "SELECT dt, SUM(amount) FROM fct_orders GROUP BY dt",
                                    SYNCED,
                                    DataSourceType.H2))
                    .isInstanceOf(BiException.class)
                    .hasMessageContaining("别名");

            // Duplicate column alias must be rejected
            assertThatThrownBy(() ->
                            SqlDatasetInspector.inspect(
                                    c,
                                    "SELECT dt AS x, region_code AS x FROM fct_orders",
                                    SYNCED,
                                    DataSourceType.H2))
                    .isInstanceOf(BiException.class)
                    .hasMessageContaining("重复列名");
        }
    }

    @Test
    void sqlServerQueriesMustWorkAsASubquery() {
        assertRejected(
                DataSourceType.SQLSERVER,
                "SELECT dt FROM fct_orders ORDER BY dt",
                "去掉最外层的 ORDER BY");
        assertRejected(
                DataSourceType.SQLSERVER,
                "WITH b AS (SELECT dt FROM fct_orders) SELECT dt FROM b",
                "不允许在子查询中使用 WITH");
        String paged = "SELECT dt FROM fct_orders ORDER BY dt OFFSET 0 ROWS FETCH NEXT 5 ROWS ONLY";
        assertThat(
                        SqlDatasetInspector.validateSyntaxAndTables(
                                paged, SYNCED, DataSourceType.SQLSERVER))
                .containsExactly("fct_orders");
        assertThat(
                        SqlDatasetInspector.validateSyntaxAndTables(
                                "WITH b AS (SELECT dt FROM fct_orders) SELECT dt FROM b ORDER BY"
                                        + " dt",
                                SYNCED,
                                DataSourceType.CLICKHOUSE))
                .containsExactly("fct_orders");
    }

    @Test
    void tableFunctionsCannotReadUnsyncedData() {
        for (String sql :
                List.of(
                        "SELECT o.dt FROM fct_orders o, url('http://10.0.0.1/x', 'CSV') u",
                        "SELECT dt FROM fct_orders UNION ALL SELECT dt FROM remote('h', 'db',"
                                + " 't')")) {
            assertRejected(DataSourceType.CLICKHOUSE, sql, "不能使用表函数");
            assertRejected(DataSourceType.SQLSERVER, sql, "不能使用表函数");
        }
        assertRejected(
                DataSourceType.CLICKHOUSE,
                "SELECT file('/etc/passwd') AS x FROM fct_orders",
                "file()");
    }

    private static void assertRejected(DataSourceType type, String sql, String message) {
        assertThatThrownBy(() -> SqlDatasetInspector.validateSyntaxAndTables(sql, SYNCED, type))
                .isInstanceOf(BiException.class)
                .hasMessageContaining(message);
    }

    @Test
    void oracleQueriesCannotRunPackagesOrOpenAddresses() {
        for (String call :
                List.of(
                        "DBMS_XMLGEN.GETXML('select * from secrets')",
                        "UTL_HTTP.REQUEST('http://10.0.0.1')",
                        "HTTPURITYPE('http://10.0.0.1')")) {
            assertThatThrownBy(() ->
                            SqlDatasetInspector.validateSyntaxAndTables(
                                    "SELECT " + call + " AS v FROM fct_orders",
                                    SYNCED,
                                    DataSourceType.ORACLE))
                    .as(call)
                    .isInstanceOf(BiException.class)
                    .hasMessageContaining("程序包");
        }
        assertThat(
                        SqlDatasetInspector.validateSyntaxAndTables(
                                "WITH a AS (SELECT dt, NVL(amount, 0) AS amount FROM fct_orders)"
                                    + " SELECT TRUNC(dt) AS dt, SUM(amount) AS amount FROM a GROUP"
                                    + " BY TRUNC(dt)",
                                SYNCED,
                                DataSourceType.ORACLE))
                .containsExactly("fct_orders");
    }

    @Test
    void nestedCteAndOrderBySubqueryCannotBypassSyncedTables() {
        assertRejected(
                DataSourceType.POSTGRESQL,
                "SELECT b.x FROM (WITH pg_shadow AS (SELECT 1 AS x) SELECT x FROM pg_shadow) a"
                        + " JOIN pg_shadow b ON 1 = 1",
                "不在该数据源已同步的元数据中");
        assertRejected(
                DataSourceType.POSTGRESQL,
                "SELECT dt FROM fct_orders ORDER BY (SELECT COUNT(*) FROM pg_shadow)",
                "不在该数据源已同步的元数据中");
    }

    @Test
    void commonDialectsRejectDangerousFileAndNetworkFunctions() {
        assertRejected(
                DataSourceType.POSTGRESQL,
                "SELECT pg_read_file('/etc/passwd') AS v FROM fct_orders",
                "不能使用读取文件或访问外部地址的函数");
        assertRejected(
                DataSourceType.MYSQL,
                "SELECT load_file('/etc/passwd') AS v FROM fct_orders",
                "不能使用读取文件或访问外部地址的函数");
        assertRejected(
                DataSourceType.H2,
                "SELECT file_read('/etc/passwd') AS v FROM fct_orders",
                "不能使用读取文件或访问外部地址的函数");
    }
}
