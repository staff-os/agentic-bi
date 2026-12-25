package io.staffos.datasource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.DataSourceRecord.Status;
import io.staffos.datasource.crypto.SecretCipher;
import io.staffos.datasource.jdbc.ConnectionPools;
import io.staffos.datasource.jdbc.ConnectionTester;
import io.staffos.datasource.jdbc.HostPolicy;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DataSourceServiceTest {
    private static final AtomicInteger SEQ = new AtomicInteger();

    /** 含有 Base64 字母表以外的字符，密文不会碰巧包含它。 */
    private static final String PASSWORD = "pw-1";

    private String db;
    private Connection keepAlive;
    private InMemoryStore store;
    private List<Usage> usages;
    private DataSourceService service;

    @BeforeEach
    void setUp() throws Exception {
        db = "dstest" + SEQ.incrementAndGet();
        keepAlive =
                DriverManager.getConnection(
                        "jdbc:h2:mem:" + db + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
                        "sa",
                        PASSWORD);
        try (Statement s = keepAlive.createStatement()) {
            s.execute(
                    "CREATE TABLE orders (id INT PRIMARY KEY, region VARCHAR(20) NOT NULL, amount"
                            + " DECIMAL(10,2))");
            s.execute("COMMENT ON TABLE orders IS '订单'");
            s.execute("COMMENT ON COLUMN orders.amount IS '金额'");
            s.execute("INSERT INTO orders VALUES (1, '华东', 10.50), (2, '华南', 20)");
            s.execute("CREATE TABLE \"weird\"\"name\" (x INT)");
            s.execute("CREATE VIEW big_orders AS SELECT * FROM orders WHERE amount > 15");
        }
        store = new InMemoryStore();
        usages = List.of();
        service =
                new DataSourceService(
                        store,
                        new SecretCipher(Base64.getEncoder().encodeToString(new byte[32])),
                        new ConnectionTester(new HostPolicy(List.of(), true), Clock.systemUTC()),
                        new ConnectionPools(),
                        key -> usages,
                        new DataSourceService.Options(true, 100, 50, Duration.ofSeconds(5)),
                        Clock.systemUTC());
    }

    @AfterEach
    void tearDown() throws Exception {
        service.close();
        keepAlive.close();
    }

    private DataSourceDraft draft(String key, String database, String password) {
        return new DataSourceDraft(
                key,
                "测试库",
                "单元测试",
                DataSourceType.H2,
                new ConnectionSettings(null, null, database, null, "sa", null, null, 2, Map.of()),
                password);
    }

    @Test
    void createTestsSavesEncryptedAndSyncsTables() {
        DataSourceRecord r = service.create("t1", "sam", draft("sales", db, PASSWORD));
        assertThat(r.status()).isEqualTo(Status.OK);
        assertThat(r.lastTest().product()).isEqualTo("H2");
        assertThat(r.secret()).startsWith("v1:").doesNotContain(PASSWORD);
        assertThat(r.address()).isEqualTo("mem:" + db);
        assertThat(r.lastSync().tables()).isEqualTo(3);
        assertThat(r.lastSync().added()).isEqualTo(3);
        assertThat(service.list("t1")).extracting(DataSourceRecord::key).containsExactly("sales");
        assertThat(service.list("t2")).isEmpty();

        TableMeta orders = service.table("t1", "sales", "public", "orders");
        assertThat(orders.remarks()).isEqualTo("订单");
        assertThat(orders.columns())
                .extracting(TableMeta.Column::name)
                .containsExactly("id", "region", "amount");
        assertThat(orders.columns().get(0).primaryKey()).isTrue();
        assertThat(orders.columns().get(1).nullable()).isFalse();
        assertThat(orders.columns().get(2).remarks()).isEqualTo("金额");
        assertThat(service.table("t1", "sales", "public", "big_orders").type()).isEqualTo("VIEW");
    }

    @Test
    void aFailingTestBlocksCreation() {
        assertThatThrownBy(() -> service.create("t1", "sam", draft("sales", db, "wrong")))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> {
                            assertThat(e.code()).isEqualTo(ErrorCode.INVALID_REQUEST);
                            assertThat(e.details()).containsEntry("kind", "AUTH");
                        });
        TestResult missing = service.testDraft("t1", draft("x", "nosuchdb", PASSWORD), null);
        assertThat(missing.ok()).isFalse();
        assertThat(missing.kind()).isEqualTo(ErrorKind.DATABASE_NOT_FOUND);
        assertThat(missing.hint()).isNotBlank();
        assertThat(store.records).isEmpty();
    }

    @Test
    void validatesKeyNameTypeAndUniqueness() {
        assertInvalid(draft("Bad-Key", db, PASSWORD), "key");
        assertInvalid(
                new DataSourceDraft(
                        "k1",
                        " ",
                        null,
                        DataSourceType.H2,
                        draft("k", db, PASSWORD).settings(),
                        PASSWORD),
                "name");
        assertInvalid(new DataSourceDraft("k1", "n", null, null, null, PASSWORD), "type");
        assertInvalid(
                new DataSourceDraft(
                        "k1",
                        "n",
                        null,
                        DataSourceType.ORACLE,
                        draft("k", db, PASSWORD).settings(),
                        PASSWORD),
                "type");
        assertInvalid(
                new DataSourceDraft("k1", "n", null, DataSourceType.H2, null, PASSWORD),
                "settings");
        assertInvalid(
                new DataSourceDraft(
                        "k1",
                        "n",
                        "x".repeat(501),
                        DataSourceType.H2,
                        draft("k", db, PASSWORD).settings(),
                        PASSWORD),
                "description");
        service.create("t1", "sam", draft("sales", db, PASSWORD));
        assertThatThrownBy(() -> service.create("t1", "sam", draft("sales", db, PASSWORD)))
                .isInstanceOfSatisfying(
                        BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.CONFLICT));
    }

    @Test
    void updateKeepsThePasswordAndChecksTheVersion() {
        service.create("t1", "sam", draft("sales", db, PASSWORD));
        DataSourceDraft rename =
                new DataSourceDraft(
                        null, "销售库", "新描述", null, draft("sales", db, null).settings(), "");
        DataSourceRecord r = service.update("t1", "alice", "sales", rename, 1);
        assertThat(r.name()).isEqualTo("销售库");
        assertThat(r.version()).isEqualTo(2);
        assertThat(r.updatedBy()).isEqualTo("alice");
        assertThat(r.createdBy()).isEqualTo("sam");
        assertThat(service.test("t1", "sales").ok()).isTrue();

        assertThatThrownBy(() -> service.update("t1", "alice", "sales", rename, 1))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> {
                            assertThat(e.code()).isEqualTo(ErrorCode.CONFLICT);
                            assertThat(e.details()).containsEntry("currentVersion", 2L);
                        });
        DataSourceDraft wrongPassword =
                new DataSourceDraft(
                        null, "销售库", null, null, draft("sales", db, null).settings(), "nope");
        assertThatThrownBy(() -> service.update("t1", "alice", "sales", wrongPassword, 2))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("认证失败");
        assertThat(service.get("t1", "sales").version()).isEqualTo(2);
        DataSourceDraft otherType =
                new DataSourceDraft(
                        null,
                        "x",
                        null,
                        DataSourceType.MYSQL,
                        draft("sales", db, null).settings(),
                        "");
        assertInvalid(() -> service.update("t1", "alice", "sales", otherType, 2), "type");
    }

    @Test
    void editFormTestsWithTheStoredPassword() {
        service.create("t1", "sam", draft("sales", db, PASSWORD));
        assertThat(service.testDraft("t1", draft(null, db, ""), "sales").ok()).isTrue();
        assertThat(service.testDraft("t1", draft(null, db, ""), null).ok()).isFalse();
    }

    @Test
    void theStoredPasswordIsNeverSentToAnotherServerOrAccount() throws Exception {
        AtomicInteger contacted = new AtomicInteger();
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Thread.ofVirtual()
                    .start(() -> {
                        while (!server.isClosed()) {
                            try (Socket s = server.accept()) {
                                contacted.incrementAndGet();
                            } catch (IOException e) {
                                return;
                            }
                        }
                    });
            service.create("t1", "sam", draft("seed", db, PASSWORD));
            DataSourceRecord seed = store.records.get("seed");
            ConnectionSettings saved = mysql("db.example.com", 3306, "reader");
            store.insert(
                    new DataSourceRecord(
                            "sales",
                            "t1",
                            "销售",
                            null,
                            DataSourceType.MYSQL,
                            saved,
                            seed.secret(),
                            false,
                            Status.OK,
                            null,
                            null,
                            "sam",
                            seed.createdAt(),
                            "sam",
                            seed.updatedAt(),
                            1));
            for (ConnectionSettings moved :
                    List.of(
                            mysql("127.0.0.1", server.getLocalPort(), "reader"),
                            mysql("db.example.com", 3307, "reader"),
                            mysql("db.example.com", 3306, "root"))) {
                DataSourceDraft d =
                        new DataSourceDraft(null, "销售", null, DataSourceType.MYSQL, moved, "");
                assertInvalid(() -> service.testDraft("t1", d, "sales"), "password");
                assertInvalid(() -> service.update("t1", "eve", "sales", d, 1), "password");
            }
            assertThat(contacted).hasValue(0);
            assertThat(store.records.get("sales").settings()).isEqualTo(saved);
            // A password typed for the new server is used as usual.
            service.testDraft(
                    "t1",
                    new DataSourceDraft(
                            null,
                            "销售",
                            null,
                            DataSourceType.MYSQL,
                            mysql("127.0.0.1", server.getLocalPort(), "reader"),
                            "typed"),
                    "sales");
            assertThat(contacted.get()).isPositive();
        }
    }

    private static ConnectionSettings mysql(String host, int port, String user) {
        return new ConnectionSettings(
                host,
                port,
                "sales",
                null,
                user,
                ConnectionSettings.SslMode.DISABLED,
                1,
                2,
                Map.of());
    }

    @Test
    void anotherNodeFollowsAChangedConnection() throws Exception {
        service.create("t1", "sam", draft("sales", db, PASSWORD));
        try (DataSourceService other = node();
                Connection second =
                        DriverManager.getConnection(
                                "jdbc:h2:mem:" + db + "b;DATABASE_TO_LOWER=TRUE", "sa", PASSWORD)) {
            try (Statement s = second.createStatement()) {
                s.execute("CREATE TABLE orders (id INT)");
                s.execute("INSERT INTO orders VALUES (7), (8), (9)");
            }
            DataSource before = other.pool("sales").orElseThrow();
            assertThat(other.pool("sales")).containsSame(before);
            assertThat(count(before)).isEqualTo(2);

            DataSourceDraft rename =
                    new DataSourceDraft(
                            null, "改名", null, null, draft("sales", db, null).settings(), "");
            service.update("t1", "sam", "sales", rename, 1);
            assertThat(other.pool("sales")).containsSame(before);

            service.update("t1", "sam", "sales", draft(null, db + "b", ""), 2);
            assertThat(count(other.pool("sales").orElseThrow())).isEqualTo(3);

            service.delete("t1", "sales");
            assertThat(other.pool("sales")).isEmpty();
        }
    }

    private static int count(DataSource pool) throws SQLException {
        try (Connection c = pool.getConnection();
                Statement s = c.createStatement();
                ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM orders")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    @Test
    void syncReportsAddedRemovedAndChangedTables() throws Exception {
        service.create("t1", "sam", draft("sales", db, PASSWORD));
        try (Statement s = keepAlive.createStatement()) {
            s.execute("ALTER TABLE orders ADD COLUMN channel VARCHAR(10)");
            s.execute("DROP VIEW big_orders");
            s.execute("CREATE TABLE refunds (id INT)");
        }
        SyncSummary sum = service.sync("t1", "sales");
        assertThat(sum.tables()).isEqualTo(3);
        assertThat(sum.added()).isEqualTo(1);
        assertThat(sum.removed()).isEqualTo(1);
        assertThat(sum.changed()).isEqualTo(1);
        assertThat(sum.truncated()).isFalse();
        assertThat(service.get("t1", "sales").lastSync()).isEqualTo(sum);
        assertThat(service.tables("t1", "sales"))
                .extracting(TableMeta::name)
                .containsExactly("orders", "refunds", "weird\"name");
        assertThat(sum.changes())
                .extracting(c -> c.kind() + " " + c.table().replaceFirst("^.*[.]", ""))
                .containsExactlyInAnyOrder("CHANGED orders", "ADDED refunds", "REMOVED big_orders");
        assertThat(sum.changes())
                .filteredOn(c -> c.kind() == TableChange.Kind.CHANGED)
                .flatExtracting(TableChange::columns)
                .singleElement()
                .returns("channel", TableChange.ColumnChange::name)
                .returns(null, TableChange.ColumnChange::from);

        // A later sync that finds nothing keeps the last differences.
        SyncSummary again = service.sync("t1", "sales");
        assertThat(again.changed()).isZero();
        assertThat(again.changedAt()).isEqualTo(sum.at());
        assertThat(again.changes()).isEqualTo(sum.changes());
        assertThat(again.brief().changes()).isEmpty();
    }

    @Test
    void theFirstSyncListsNoChanges() {
        var first = service.create("t1", "sam", draft("sales", db, PASSWORD)).lastSync();
        assertThat(first.added()).isEqualTo(3);
        assertThat(first.changes()).isEmpty();
        assertThat(first.changedAt()).isNull();
    }

    @Test
    void previewReadsOnlySyncedTablesAndQuotesNames() {
        service.create("t1", "sam", draft("sales", db, PASSWORD));
        var p = service.preview("t1", "sales", "public", "orders", Set.of("amount"));
        assertThat(p.columns()).containsExactly("id", "region", "amount");
        assertThat(p.rows()).hasSize(2);
        assertThat(p.rows().get(0)).containsExactly(1, "华东", TablePreview.MASK);
        assertThat(p.masked()).containsExactly("amount");
        assertThat(service.preview("t1", "sales", "public", "orders", Set.of()).rows().get(0))
                .containsExactly(1, "华东", "10.50");
        assertThat(service.preview("t1", "sales", "public", "weird\"name", Set.of()).rows())
                .isEmpty();
        assertThatThrownBy(() ->
                        service.preview(
                                "t1", "sales", "public", "orders; DROP TABLE orders", Set.of()))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.NOT_FOUND));
    }

    @Test
    void deleteIsBlockedWhileDatasetsUseTheSource() {
        service.create("t1", "sam", draft("sales", db, PASSWORD));
        usages = List.of(new Usage("dataset", "orders", "订单明细"));
        assertThat(service.usage("t1", "sales")).hasSize(1);
        assertThatThrownBy(() -> service.delete("t1", "sales"))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> {
                            assertThat(e.code()).isEqualTo(ErrorCode.CONFLICT);
                            assertThat(e.details()).containsEntry("usages", List.of("订单明细"));
                        });
        usages = List.of();
        assertThat(service.pool("sales")).isPresent();
        service.delete("t1", "sales");
        assertThat(store.records).isEmpty();
        assertThat(service.pool("sales")).isEmpty();
        assertThatThrownBy(() -> service.get("t1", "sales"))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.NOT_FOUND));
    }

    @Test
    void builtInSourcesAreSharedReadOnlyAndUsable() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + db);
        ds.setUser("sa");
        ds.setPassword(PASSWORD);
        service.registerBuiltIn(
                new DataSourceService.BuiltIn("warehouse", "演示数仓", "内置", DataSourceType.H2, ds));
        service.registerBuiltIn(
                new DataSourceService.BuiltIn("warehouse", "演示数仓", "内置", DataSourceType.H2, ds));
        DataSourceRecord r = service.get("t9", "warehouse");
        assertThat(r.builtIn()).isTrue();
        assertThat(r.status()).isEqualTo(Status.UNTESTED);
        assertThat(r.address()).isEqualTo("部署配置 · warehouse");
        assertThat(service.test("t9", "warehouse").ok()).isTrue();
        assertThat(service.get("t9", "warehouse").status()).isEqualTo(Status.OK);
        assertThat(service.sync("t9", "warehouse").tables()).isEqualTo(3);
        assertThat(service.pool("warehouse")).containsSame(ds);
        assertThatThrownBy(() -> service.delete("t9", "warehouse"))
                .isInstanceOfSatisfying(
                        BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.CONFLICT));
        assertThatThrownBy(() ->
                        service.update("t9", "sam", "warehouse", draft(null, db, ""), r.version()))
                .isInstanceOfSatisfying(
                        BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.CONFLICT));
        assertThatThrownBy(() -> service.create("t1", "sam", draft("warehouse", db, PASSWORD)))
                .isInstanceOfSatisfying(
                        BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.CONFLICT));
    }

    @Test
    void poolsAreRebuiltLazilyAfterARestart() {
        service.create("t1", "sam", draft("sales", db, PASSWORD));
        try (DataSourceService restarted = node()) {
            assertThat(restarted.pool("sales")).isPresent();
            assertThat(restarted.pool("nope")).isEmpty();
            assertThat(restarted.types()).doesNotContain(DataSourceType.H2);
            assertThat(service.types()).contains(DataSourceType.H2);
        }
    }

    /** Another instance of the platform on the same metadata store. */
    private DataSourceService node() {
        return new DataSourceService(
                store,
                new SecretCipher(Base64.getEncoder().encodeToString(new byte[32])),
                new ConnectionTester(new HostPolicy(List.of(), true), Clock.systemUTC()),
                new ConnectionPools(),
                key -> List.of(),
                DataSourceService.Options.defaults(),
                Clock.systemUTC());
    }

    private void assertInvalid(DataSourceDraft d, String field) {
        assertInvalid(() -> service.create("t1", "sam", d), field);
    }

    private static void assertInvalid(
            org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String field) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> {
                            assertThat(e.code()).isEqualTo(ErrorCode.INVALID_REQUEST);
                            assertThat(e.details()).containsEntry("field", field);
                        });
    }
}
