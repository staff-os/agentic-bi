package io.staffos.datasource.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceType;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ConnectionPoolsTest {
    private final String db = "pools" + UUID.randomUUID().toString().replace("-", "");
    private Connection keepAlive;

    @BeforeEach
    void open() throws SQLException {
        keepAlive = DriverManager.getConnection("jdbc:h2:mem:" + db, "sa", "");
    }

    @AfterEach
    void close() throws SQLException {
        keepAlive.close();
    }

    private ConnectionPools.Target target(int size, String secret) {
        return new ConnectionPools.Target(
                DataSourceType.H2,
                new ConnectionSettings(null, null, db, null, "sa", null, 5, size, Map.of()),
                secret);
    }

    private static ConnectionPools pools(Duration limit) {
        return new ConnectionPools(new PoolRetirer(Duration.ofMillis(50), limit));
    }

    private static void query(Connection c) throws SQLException {
        try (Statement s = c.createStatement();
                ResultSet rs = s.executeQuery("SELECT 1")) {
            assertThat(rs.next()).isTrue();
        }
    }

    private static boolean closesSoon(DataSource pool) throws InterruptedException {
        for (int i = 0; i < 100 && !((HikariDataSource) pool).isClosed(); i++) {
            Thread.sleep(50);
        }
        return ((HikariDataSource) pool).isClosed();
    }

    @Test
    void aPoolIsReusedUntilItsTargetChanges() {
        try (ConnectionPools pools = pools(Duration.ofSeconds(30))) {
            DataSource first = pools.get("a", target(2, "v1:x"), () -> "");
            assertThat(pools.get("a", target(2, "v1:x"), () -> "")).isSameAs(first);
            DataSource resized = pools.get("a", target(3, "v1:x"), () -> "");
            assertThat(resized).isNotSameAs(first);
            assertThat(pools.get("a", target(3, "v1:y"), () -> "")).isNotSameAs(resized);
        }
    }

    @Test
    void aReplacedPoolClosesOnlyAfterItsQueriesFinish() throws Exception {
        try (ConnectionPools pools = pools(Duration.ofSeconds(30))) {
            DataSource old = pools.get("a", target(2, "v1:x"), () -> "");
            try (Connection running = old.getConnection()) {
                DataSource current = pools.get("a", target(3, "v1:x"), () -> "");
                Thread.sleep(600);
                query(running);
                try (Connection c = current.getConnection()) {
                    query(c);
                }
            }
            assertThat(closesSoon(old)).isTrue();
        }
    }

    @Test
    void aRemovedPoolClosesAtTheLimitEvenIfNeverReturned() throws Exception {
        try (ConnectionPools pools = pools(Duration.ofMillis(300))) {
            DataSource old = pools.get("a", target(2, "v1:x"), () -> "");
            try (Connection neverReturned = old.getConnection()) {
                query(neverReturned);
                pools.remove("a");
                assertThat(closesSoon(old)).isTrue();
            }
        }
    }

    @Test
    void shutdownClosesRetiringPoolsToo() {
        ConnectionPools pools =
                new ConnectionPools(new PoolRetirer(Duration.ofMinutes(1), Duration.ofMinutes(1)));
        DataSource old = pools.get("a", target(2, "v1:x"), () -> "");
        DataSource current = pools.get("a", target(3, "v1:x"), () -> "");
        pools.close();
        assertThat(((HikariDataSource) old).isClosed()).isTrue();
        assertThat(((HikariDataSource) current).isClosed()).isTrue();
    }
}
