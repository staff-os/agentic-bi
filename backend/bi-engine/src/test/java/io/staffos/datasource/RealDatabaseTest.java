package io.staffos.datasource;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.datasource.crypto.SecretCipher;
import io.staffos.datasource.jdbc.ConnectionPools;
import io.staffos.datasource.jdbc.ConnectionTester;
import io.staffos.datasource.jdbc.HostPolicy;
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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Connects to real MySQL and PostgreSQL servers with least-privilege accounts. Needs Docker. */
@Tag("docker")
@Testcontainers(disabledWithoutDocker = true)
class RealDatabaseTest {
    // 数据目录放内存，避免机械盘拖慢初始化。容器仍按次新建并销毁。
    @Container
    static final MySQLContainer MYSQL =
            new MySQLContainer("mysql:8.4").withTmpFs(Map.of("/var/lib/mysql", "rw"));

    @Container
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer("postgres:17-alpine")
                    .withTmpFs(Map.of("/var/lib/postgresql/data", "rw"));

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

    @Test
    void mysqlWithAReadOnlyAccount() throws Exception {
        try (Connection c =
                        DriverManager.getConnection(
                                MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
                Statement s = c.createStatement()) {
            s.execute(
                    "CREATE TABLE orders (id INT PRIMARY KEY, region VARCHAR(20) COMMENT '大区',"
                            + " amount DECIMAL(10,2)) COMMENT '订单'");
            s.execute("INSERT INTO orders VALUES (1, '华东', 10.5)");
            s.execute("CREATE USER 'bi_reader'@'%' IDENTIFIED BY 'reader-pw'");
            s.execute(
                    "GRANT SELECT, SHOW VIEW ON "
                            + MYSQL.getDatabaseName()
                            + ".* TO 'bi_reader'@'%'");
        }
        var settings =
                new ConnectionSettings(
                        MYSQL.getHost(),
                        MYSQL.getMappedPort(3306),
                        MYSQL.getDatabaseName(),
                        null,
                        "bi_reader",
                        ConnectionSettings.SslMode.PREFERRED,
                        10,
                        2,
                        Map.of("allowPublicKeyRetrieval", "true"));

        TestResult wrong =
                service.testDraft(
                        "t1",
                        new DataSourceDraft("m", "m", null, DataSourceType.MYSQL, settings, "bad"),
                        null);
        assertThat(wrong.kind()).isEqualTo(ErrorKind.AUTH);

        DataSourceRecord r =
                service.create(
                        "t1",
                        "sam",
                        new DataSourceDraft(
                                "mysql_sales",
                                "销售",
                                null,
                                DataSourceType.MYSQL,
                                settings,
                                "reader-pw"));
        assertThat(r.lastTest().product()).isEqualTo("MySQL");
        assertThat(r.lastSync().tables()).isEqualTo(1);
        TableMeta orders = service.tables("t1", "mysql_sales").get(0);
        assertThat(orders.remarks()).isEqualTo("订单");
        assertThat(orders.columns().get(1).remarks()).isEqualTo("大区");
        assertThat(orders.schema()).isEqualTo(MYSQL.getDatabaseName());
        assertThat(service.keys("t1", "mysql_sales", orders).primary()).containsExactly("id");
        var preview =
                service.preview("t1", "mysql_sales", orders.schema(), orders.name(), Set.of());
        assertThat(preview.rows()).hasSize(1);
    }

    @Test
    void postgresWithASchema() throws Exception {
        try (Connection c =
                        DriverManager.getConnection(
                                POSTGRES.getJdbcUrl(),
                                POSTGRES.getUsername(),
                                POSTGRES.getPassword());
                Statement s = c.createStatement()) {
            s.execute("CREATE SCHEMA mart");
            s.execute("CREATE TABLE mart.orders (id INT PRIMARY KEY, region TEXT)");
            s.execute("COMMENT ON TABLE mart.orders IS '订单'");
            s.execute("INSERT INTO mart.orders VALUES (1, '华东')");
            s.execute("CREATE TABLE public.other (x INT)");
            s.execute("CREATE ROLE bi_reader LOGIN PASSWORD 'reader-pw'");
            s.execute("GRANT USAGE ON SCHEMA mart TO bi_reader");
            s.execute("GRANT SELECT ON ALL TABLES IN SCHEMA mart TO bi_reader");
        }
        var settings =
                new ConnectionSettings(
                        POSTGRES.getHost(),
                        POSTGRES.getMappedPort(5432),
                        POSTGRES.getDatabaseName(),
                        "mart",
                        "bi_reader",
                        ConnectionSettings.SslMode.DISABLED,
                        10,
                        2,
                        Map.of());
        TestResult missing =
                service.testDraft(
                        "t1",
                        new DataSourceDraft(
                                "p",
                                "p",
                                null,
                                DataSourceType.POSTGRESQL,
                                new ConnectionSettings(
                                        POSTGRES.getHost(),
                                        POSTGRES.getMappedPort(5432),
                                        "nosuchdb",
                                        null,
                                        "bi_reader",
                                        ConnectionSettings.SslMode.DISABLED,
                                        10,
                                        2,
                                        Map.of()),
                                "reader-pw"),
                        null);
        assertThat(missing.kind()).isEqualTo(ErrorKind.DATABASE_NOT_FOUND);

        DataSourceRecord r =
                service.create(
                        "t1",
                        "sam",
                        new DataSourceDraft(
                                "pg_mart",
                                "集市",
                                null,
                                DataSourceType.POSTGRESQL,
                                settings,
                                "reader-pw"));
        assertThat(r.lastTest().product()).isEqualTo("PostgreSQL");
        assertThat(service.tables("t1", "pg_mart"))
                .extracting(TableMeta::qualifiedName)
                .containsExactly("mart.orders");
        var orders = service.tables("t1", "pg_mart").getFirst();
        assertThat(service.keys("t1", "pg_mart", orders).primary()).containsExactly("id");
        assertThat(service.preview("t1", "pg_mart", "mart", "orders", Set.of()).rows())
                .containsExactly(List.of(1, "华东"));
    }
}
