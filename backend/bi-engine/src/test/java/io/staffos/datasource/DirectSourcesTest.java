package io.staffos.datasource;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.datasource.ConnectionSettings.SslMode;
import io.staffos.datasource.crypto.SecretCipher;
import io.staffos.datasource.jdbc.ConnectionPools;
import io.staffos.datasource.jdbc.ConnectionTester;
import io.staffos.datasource.jdbc.HostPolicy;
import io.staffos.query.compile.Dialect;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

/** Connects to real SQL Server and ClickHouse servers with read-only accounts. Needs Docker. */
@Tag("docker")
@Testcontainers(disabledWithoutDocker = true)
class DirectSourcesTest {
    private static final String READER_PASSWORD = "Reader-pw-2026";

    // 大内存宿主机上按临时直连库的需要分配内存，避免为宿主机全部可用内存初始化缓冲池。
    // 数据目录放内存，避免机械盘拖慢初始化。镜像以 mssql 用户（10001）运行，挂载时需指定属主。
    @Container
    static final MSSQLServerContainer SQLSERVER =
            new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest")
                    .acceptLicense()
                    .withEnv("MSSQL_MEMORY_LIMIT_MB", "4096")
                    .withTmpFs(Map.of("/var/opt/mssql", "rw,uid=10001,gid=0,mode=0770"));

    @Container
    static final ClickHouseContainer CLICKHOUSE =
            new ClickHouseContainer("clickhouse/clickhouse-server:24.8")
                    .withEnv("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT", "1")
                    .withTmpFs(Map.of("/var/lib/clickhouse", "rw"));

    private DataSourceService service;

    @BeforeEach
    void setUp() {
        service =
                new DataSourceService(
                        new InMemoryStore(),
                        new SecretCipher(Base64.getEncoder().encodeToString(new byte[32])),
                        new ConnectionTester(new HostPolicy(List.of(), true), Clock.systemUTC()),
                        new ConnectionPools(),
                        key -> List.of(),
                        new DataSourceService.Options(false, 100, 50, Duration.ofSeconds(10)),
                        Clock.systemUTC());
    }

    @AfterEach
    void tearDown() {
        service.close();
    }

    private TestResult draft(DataSourceType type, ConnectionSettings s, String password) {
        return service.testDraft(
                "t1", new DataSourceDraft("d", "d", null, type, s, password), null);
    }

    private List<List<Object>> rows(String source, String sql, Object... params) {
        return service.select("t1", source, sql, List.of(params), Map.of()).rows();
    }

    @Test
    void sqlServer() throws Exception {
        try (Connection c =
                        DriverManager.getConnection(
                                SQLSERVER.getJdbcUrl(),
                                SQLSERVER.getUsername(),
                                SQLSERVER.getPassword());
                Statement s = c.createStatement()) {
            s.execute("CREATE SCHEMA mart");
            s.execute(
                    "CREATE TABLE mart.orders (id INT IDENTITY PRIMARY KEY, region NVARCHAR(20),"
                            + " qty INT, amount DECIMAL(10,2), paid BIT, created DATETIME, ver"
                            + " ROWVERSION)");
            s.execute(
                    "EXEC sp_addextendedproperty 'MS_Description', N'订单', 'SCHEMA', 'mart',"
                            + " 'TABLE', 'orders'");
            s.execute(
                    "EXEC sp_addextendedproperty 'MS_Description', N'大区', 'SCHEMA', 'mart',"
                            + " 'TABLE', 'orders', 'COLUMN', 'region'");
            s.execute(
                    "INSERT INTO mart.orders (region, qty, amount, paid, created) VALUES"
                            + " (N'华东', 2000000000, 10.5, 1, '20261201 10:30'),"
                            + " (N'华东', 2000000000, 20.5, 0, '20261206 23:59')");
            s.execute("CREATE TABLE dbo.orders (id INT)");
            s.execute("CREATE LOGIN bi_reader WITH PASSWORD = '" + READER_PASSWORD + "'");
            s.execute("CREATE USER bi_reader FOR LOGIN bi_reader WITH DEFAULT_SCHEMA = mart");
            s.execute("GRANT SELECT ON SCHEMA::mart TO bi_reader");
        }
        ConnectionSettings mart = sqlServer("master", "mart");
        assertThat(draft(DataSourceType.SQLSERVER, mart, "wrong").kind()).isEqualTo(ErrorKind.AUTH);
        TestResult other =
                draft(DataSourceType.SQLSERVER, sqlServer("master", null), READER_PASSWORD);
        assertThat(other.kind()).isEqualTo(ErrorKind.PRIVILEGE);
        assertThat(other.detail()).contains("默认 Schema 不是 dbo");

        DataSourceRecord r =
                service.create(
                        "t1",
                        "sam",
                        new DataSourceDraft(
                                "ms", "销售", null, DataSourceType.SQLSERVER, mart, READER_PASSWORD));
        assertThat(r.lastTest().product()).isEqualTo("Microsoft SQL Server");
        List<TableMeta> tables = service.tables("t1", "ms");
        assertThat(tables).extracting(TableMeta::qualifiedName).containsExactly("mart.orders");
        TableMeta orders = tables.getFirst();
        assertThat(orders.remarks()).isEqualTo("订单");
        assertThat(orders.columns())
                .extracting(TableMeta.Column::dataType)
                .containsExactly(
                        "int", "nvarchar", "int", "decimal", "bit", "datetime", "rowversion");
        assertThat(orders.columns().get(0).primaryKey()).isTrue();
        assertThat(orders.columns().get(1).remarks()).isEqualTo("大区");
        assertThat(service.keys("t1", "ms", orders).primary()).containsExactly("id");
        assertThat(service.preview("t1", "ms", "mart", "orders", Set.of()).rows()).hasSize(2);
        assertThat(
                        service.checkJoin(
                                        "t1",
                                        "ms",
                                        "orders",
                                        "orders",
                                        List.of("id"),
                                        List.of("id"))
                                .completed())
                .isTrue();
        assertThat(service.checkSql("t1", "ms", "SELECT region, qty FROM orders").rows())
                .hasSize(2);
        assertThat(service.sqlShape("t1", "ms", "SELECT region, qty FROM orders").columns())
                .containsExactly("region", "qty");
        assertThat(service.sqlShape("t1", "ms", "SELECT gone FROM orders").problem()).isNotNull();

        Dialect d = Dialect.SQLSERVER;
        for (String grain : List.of("day", "week", "month", "quarter", "year")) {
            String day = d.bucket(d.day("f.created"), grain);
            assertThat(
                            rows(
                                    "ms",
                                    "SELECT "
                                            + day
                                            + " AS period, CAST(SUM(CAST(f.qty AS DECIMAL(38, 10)))"
                                            + " AS FLOAT) AS qty FROM orders f WHERE f.region = ?"
                                            + " GROUP BY "
                                            + day
                                            + " ORDER BY period OFFSET 0 ROWS FETCH NEXT 5 ROWS"
                                            + " ONLY",
                                    "华东"))
                    .as(grain)
                    .hasSize("day".equals(grain) ? 2 : 1);
        }
    }

    private static ConnectionSettings sqlServer(String database, String schema) {
        return new ConnectionSettings(
                SQLSERVER.getHost(),
                SQLSERVER.getMappedPort(1433),
                database,
                schema,
                "bi_reader",
                SslMode.REQUIRED,
                10,
                2,
                Map.of());
    }

    @Test
    void clickHouse() throws Exception {
        String url =
                "jdbc:clickhouse://" + CLICKHOUSE.getHost() + ":" + CLICKHOUSE.getMappedPort(8123);
        try (Connection c =
                        DriverManager.getConnection(
                                url, CLICKHOUSE.getUsername(), CLICKHOUSE.getPassword());
                Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE mart");
            s.execute(
                    "CREATE TABLE mart.orders (id UInt64, region LowCardinality(Nullable(String))"
                            + " COMMENT '大区', amount Decimal(10, 2), created DateTime)"
                            + " ENGINE = MergeTree ORDER BY id COMMENT '订单'");
            s.execute(
                    "INSERT INTO mart.orders VALUES (1, '华东', 10.5, '2026-12-01 10:30:00'),"
                            + " (1, '华东', 20.5, '2026-12-06 23:59:00')");
            s.execute("CREATE USER bi_reader IDENTIFIED BY '" + READER_PASSWORD + "'");
            s.execute("GRANT SELECT ON mart.* TO bi_reader");
        }
        assertThat(draft(DataSourceType.CLICKHOUSE, clickHouse("mart"), "wrong").kind())
                .isEqualTo(ErrorKind.AUTH);
        assertThat(draft(DataSourceType.CLICKHOUSE, clickHouse("nosuchdb"), READER_PASSWORD).ok())
                .isFalse();

        DataSourceRecord r =
                service.create(
                        "t1",
                        "sam",
                        new DataSourceDraft(
                                "ch",
                                "明细",
                                null,
                                DataSourceType.CLICKHOUSE,
                                clickHouse("mart"),
                                READER_PASSWORD));
        assertThat(r.lastTest().product()).isEqualTo("ClickHouse");
        TableMeta orders = service.tables("t1", "ch").getFirst();
        assertThat(orders.qualifiedName()).isEqualTo("mart.orders");
        assertThat(orders.remarks()).isEqualTo("订单");
        assertThat(orders.columns())
                .extracting(TableMeta.Column::dataType)
                .containsExactly("UInt64", "String", "Decimal(10, 2)", "DateTime");
        assertThat(orders.columns()).noneMatch(TableMeta.Column::primaryKey);
        var keys = service.keys("t1", "ch", orders);
        assertThat(keys.current()).isTrue();
        assertThat(keys.primary()).isEmpty();
        assertThat(keys.foreign()).isEmpty();
        assertThat(service.preview("t1", "ch", "mart", "orders", Set.of()).rows()).hasSize(2);
        JoinCheck join =
                service.checkJoin("t1", "ch", "orders", "orders", List.of("id"), List.of("id"));
        assertThat(join.lookupUnique()).isFalse();
        assertThat(service.checkSql("t1", "ch", "SELECT region, amount FROM orders").rows())
                .hasSize(2);
        assertThat(service.sqlShape("t1", "ch", "SELECT region, amount FROM orders").columns())
                .containsExactly("region", "amount");
        assertThat(service.sqlShape("t1", "ch", "SELECT gone FROM orders").problem()).isNotNull();
        // An empty sum is NULL, as in every other database.
        assertThat(rows("ch", "SELECT SUM(f.amount) AS v FROM orders f WHERE 1 = 0").getFirst())
                .containsOnlyNulls();

        Dialect d = Dialect.CLICKHOUSE;
        for (String grain : List.of("day", "week", "month", "quarter", "year")) {
            String day = d.bucket(d.day("f.created"), grain);
            assertThat(
                            rows(
                                    "ch",
                                    "SELECT "
                                            + day
                                            + " AS period, CAST(SUM(f.amount) AS Nullable(Float64))"
                                            + " AS amount FROM orders f WHERE f.region = ? GROUP BY"
                                            + " "
                                            + day
                                            + " ORDER BY period LIMIT 5",
                                    "华东"))
                    .as(grain)
                    .hasSize("day".equals(grain) ? 2 : 1);
        }
    }

    private static ConnectionSettings clickHouse(String database) {
        return new ConnectionSettings(
                CLICKHOUSE.getHost(),
                CLICKHOUSE.getMappedPort(8123),
                database,
                null,
                "bi_reader",
                SslMode.DISABLED,
                10,
                2,
                Map.of());
    }
}
