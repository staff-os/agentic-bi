package io.staffos.datasource;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.datasource.crypto.SecretCipher;
import io.staffos.datasource.jdbc.ConnectionPools;
import io.staffos.datasource.jdbc.ConnectionTester;
import io.staffos.datasource.jdbc.HostPolicy;
import io.staffos.datasource.jdbc.VendorDrivers;
import io.staffos.query.compile.Dialect;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Reads a real Oracle database, which the project cannot provide: neither the driver nor the
 * database may be shipped with it. Set {@code BI_ORACLE_TEST_DRIVERS} to a directory holding {@code
 * oracle/ojdbc*.jar} and {@code BI_ORACLE_TEST_HOST}, {@code _PORT}, {@code _SERVICE}, {@code
 * _USER}, {@code _PASSWORD} to an account of an empty test schema. The table {@code
 * BI_CHECK_ORDERS} is dropped and created there.
 */
@EnabledIfEnvironmentVariable(named = "BI_ORACLE_TEST_DRIVERS", matches = ".+")
class OracleLiveTest {
    private static String env(String name) {
        return String.valueOf(System.getenv("BI_ORACLE_TEST_" + name));
    }

    private static ConnectionSettings settings() {
        return new ConnectionSettings(
                env("HOST"),
                Integer.valueOf(env("PORT")),
                env("SERVICE"),
                null,
                env("USER"),
                null,
                10,
                2,
                Map.of());
    }

    private static void prepare(VendorDrivers drivers) throws SQLException {
        Properties p = new Properties();
        p.setProperty("user", env("USER"));
        p.setProperty("password", env("PASSWORD"));
        String url =
                "jdbc:oracle:thin:@//" + env("HOST") + ":" + env("PORT") + "/" + env("SERVICE");
        try (Connection c = drivers.connect(DataSourceType.ORACLE, url, p);
                Statement s = c.createStatement()) {
            try {
                s.execute("DROP TABLE bi_check_orders");
            } catch (SQLException e) {
                assertThat(e.getErrorCode()).isEqualTo(942);
            }
            s.execute(
                    "CREATE TABLE bi_check_orders (id NUMBER(10) PRIMARY KEY, region NVARCHAR2(20),"
                        + " code CHAR(4), amount NUMBER(10, 2), created DATE, paid_at TIMESTAMP)");
            s.execute("COMMENT ON COLUMN bi_check_orders.region IS '大区'");
            s.execute(
                    "INSERT INTO bi_check_orders VALUES (1, '华东', 'a', 10.5,"
                            + " TO_DATE('2026-12-01 10:30', 'YYYY-MM-DD HH24:MI'), SYSTIMESTAMP)");
            s.execute(
                    "INSERT INTO bi_check_orders VALUES (2, '华东', 'a', 20.5,"
                            + " TO_DATE('2026-12-06 23:59', 'YYYY-MM-DD HH24:MI'), SYSTIMESTAMP)");
        }
    }

    @Test
    void readsTablesAndGroupsByPeriod() throws Exception {
        try (VendorDrivers drivers = new VendorDrivers(Path.of(env("DRIVERS")));
                DataSourceService service =
                        new DataSourceService(
                                new InMemoryStore(),
                                new SecretCipher(Base64.getEncoder().encodeToString(new byte[32])),
                                new ConnectionTester(
                                        new HostPolicy(List.of(), true),
                                        Clock.systemUTC(),
                                        drivers),
                                new ConnectionPools(drivers),
                                key -> List.of(),
                                new DataSourceService.Options(
                                        false, 1000, 50, Duration.ofSeconds(10)),
                                Clock.systemUTC())) {
            prepare(drivers);
            DataSourceDraft wrong =
                    new DataSourceDraft(
                            "ora", "d", null, DataSourceType.ORACLE, settings(), "no-such-pw");
            assertThat(service.testDraft("t1", wrong, null).kind()).isEqualTo(ErrorKind.AUTH);
            service.create(
                    "t1",
                    "sam",
                    new DataSourceDraft(
                            "ora", "订单", null, DataSourceType.ORACLE, settings(), env("PASSWORD")));
            TableMeta orders =
                    service.tables("t1", "ora").stream()
                            .filter(t -> t.name().equals("BI_CHECK_ORDERS"))
                            .findFirst()
                            .orElseThrow();
            assertThat(orders.columns())
                    .extracting(TableMeta.Column::dataType)
                    .containsExactly("NUMBER", "NVARCHAR2", "CHAR", "NUMBER", "DATE", "TIMESTAMP");
            assertThat(orders.columns().get(1).remarks()).isEqualTo("大区");
            assertThat(service.keys("t1", "ora", orders).primary()).containsExactly("ID");
            assertThat(
                            service.preview("t1", "ora", orders.schema(), orders.name(), Set.of())
                                    .rows())
                    .hasSize(2);
            List<String> id = List.of("id");
            assertThat(
                            service.checkJoin("t1", "ora", orders.name(), orders.name(), id, id)
                                    .lookupUnique())
                    .isTrue();
            assertThat(service.distinctValues("t1", "ora", orders.name(), "region", 5)).hasSize(1);
            Dialect d = Dialect.ORACLE;
            for (String grain : List.of("day", "week", "month", "quarter", "year")) {
                String day = d.bucket(d.day("f.created"), grain);
                String sql =
                        "SELECT %s AS period, SUM(f.amount) AS n FROM bi_check_orders f WHERE"
                            + " f.code = ? AND f.region = ? GROUP BY %s ORDER BY period FETCH FIRST"
                            + " 5 ROWS ONLY";
                assertThat(
                                service.select(
                                                "t1",
                                                "ora",
                                                sql.formatted(day, day),
                                                List.of("a", "华东"),
                                                Map.of())
                                        .rows())
                        .as(grain)
                        .hasSize("day".equals(grain) ? 2 : 1);
            }
        }
    }
}
