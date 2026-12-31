package io.staffos.datasource.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class JoinAuditTest {
    @Test
    void duplicateExpansionAndOrphansStayVisibleWhenMoneyCancels() throws Exception {
        try (var c = DriverManager.getConnection("jdbc:h2:mem:;DATABASE_TO_LOWER=TRUE");
                var sql = c.createStatement()) {
            sql.execute(
                    "CREATE TABLE paid(org int, id int, shop int, amount decimal(30,2), primary"
                            + " key(org,id))");
            sql.execute("CREATE TABLE shops(org int, shop int)");
            sql.execute("INSERT INTO shops VALUES(1,1),(1,1),(1,1),(2,1),(3,1),(3,1)");
            sql.execute(
                    "INSERT INTO paid"
                        + " VALUES(1,1,1,50),(1,2,1,-50),(2,1,1,12345678901234567890.01),(2,2,null,null),(4,1,1,0)");
            var cols = List.of("org", "shop");
            var check =
                    JoinAudit.read(
                            c,
                            "paid",
                            "shops",
                            cols,
                            cols,
                            List.of("org", "id"),
                            List.of("amount"),
                            Duration.ofSeconds(3));
            assertThat(check.beforeRows()).isEqualTo(5);
            assertThat(check.afterRows()).isEqualTo(9);
            assertThat(check.beforeIdentities()).isEqualTo(5L);
            assertThat(check.afterIdentities()).isEqualTo(5L);
            assertThat(check.multipleRows()).isEqualTo(2);
            assertThat(check.duplicateGroups()).isEqualTo(2);
            assertThat(check.unmatchedRows()).isEqualTo(2);
            assertThat(check.nullRows()).isEqualTo(1);
            var total = new BigDecimal("12345678901234567890.01");
            assertThat(check.sums().getFirst().before()).isEqualByComparingTo(total);
            assertThat(check.sums().getFirst().after()).isEqualByComparingTo(total);
            sql.execute("DELETE FROM paid WHERE id=2");
            var more =
                    JoinAudit.read(
                            c,
                            "paid",
                            "shops",
                            cols,
                            cols,
                            List.of(),
                            List.of("amount"),
                            Duration.ofSeconds(3));
            assertThat(more.beforeIdentities()).isNull();
            assertThat(more.afterIdentities()).isNull();
            assertThat(more.sums().getFirst().after())
                    .isEqualByComparingTo(total.add(BigDecimal.valueOf(150)));
            sql.execute("DELETE FROM paid");
            var empty =
                    JoinAudit.read(
                            c,
                            "paid",
                            "shops",
                            cols,
                            cols,
                            List.of(),
                            List.of("amount"),
                            Duration.ofSeconds(3));
            assertThat(empty.beforeRows()).isZero();
            assertThat(empty.sums().getFirst().before()).isNull();
        }
    }

    @Test
    void boundaryIsNotMistakenForCompleteEvidence() throws Exception {
        try (var c = DriverManager.getConnection("jdbc:h2:mem:;DATABASE_TO_LOWER=TRUE");
                var sql = c.createStatement()) {
            sql.execute("CREATE TABLE paid AS SELECT 1 AS k FROM SYSTEM_RANGE(1,10000)");
            sql.execute("CREATE TABLE shops AS SELECT 1 AS k");
            var keys = List.of("k");
            assertThat(TableProfiler.inspect(c, "paid", "shops", keys, keys, true).completed())
                    .isTrue();
            sql.execute("INSERT INTO paid VALUES(2)");
            assertThat(TableProfiler.inspect(c, "paid", "shops", keys, keys).matchedRows())
                    .isEqualTo(10000L);
            assertThat(TableProfiler.inspect(c, "paid", "shops", keys, keys, true).completed())
                    .isFalse();
            assertThat(
                            JoinAudit.read(
                                            c,
                                            "paid",
                                            "shops",
                                            keys,
                                            keys,
                                            List.of(),
                                            List.of(),
                                            Duration.ofSeconds(3))
                                    .unmatchedRows())
                    .isOne();
        }
    }
}
