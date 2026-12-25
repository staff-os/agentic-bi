package io.staffos.datasource.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.ErrorKind;
import io.staffos.datasource.TestResult;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What the real ClickHouse driver makes of the platform's URL, against a local stand-in. */
class ClickHouseDriverTest {
    private FakeClickHouse server;
    private ConnectionTester tester;

    @BeforeEach
    void start() throws Exception {
        server = new FakeClickHouse();
        tester = new ConnectionTester(new HostPolicy(List.of(), true), Clock.systemUTC());
    }

    @AfterEach
    void stop() {
        tester.close();
        server.close();
    }

    private ConnectionSettings settings() {
        ConnectionSettings s =
                new ConnectionSettings(
                                "127.0.0.1",
                                server.port(),
                                "mart",
                                null,
                                "reader",
                                null,
                                5,
                                2,
                                Map.of("compress", "false"))
                        .withDefaults(DataSourceType.CLICKHOUSE);
        JdbcUrls.validate(DataSourceType.CLICKHOUSE, s);
        return s;
    }

    @Test
    void theConnectionTestRunsAQueryWithTheSettingsTheCompilerReliesOn() {
        TestResult r = tester.test(DataSourceType.CLICKHOUSE, settings(), "pw");

        assertThat(r.ok()).as(String.valueOf(r.detail())).isTrue();
        assertThat(r.product()).isEqualTo("ClickHouse");
        assertThat(server.last("currentDatabase").settings())
                .contains(
                        "database=mart",
                        "join_use_nulls=1",
                        "aggregate_functions_null_for_empty=1",
                        "prefer_column_name_to_alias=1",
                        "readonly=2");
    }

    @Test
    void limitsReachTheServerAndTextCannotLeaveItsQuotes() throws Exception {
        try (ConnectionPools pools = new ConnectionPools();
                Connection c =
                        pools.get(
                                        "ch",
                                        new ConnectionPools.Target(
                                                DataSourceType.CLICKHOUSE, settings(), "s"),
                                        () -> "pw")
                                .getConnection();
                PreparedStatement ps =
                        c.prepareStatement(
                                "SELECT v FROM t WHERE a = ? AND b >= CAST(? AS Date) AND c ="
                                        + " '?'")) {
            ps.setObject(1, "x\\' OR 1=1 --");
            ps.setObject(2, Date.valueOf("2026-12-01"));
            ps.setMaxRows(7);
            ps.setQueryTimeout(9);
            ps.executeQuery().close();
        }

        FakeClickHouse.Request sent = server.last("SELECT v");
        assertThat(sent.sql())
                .isEqualTo(
                        "SELECT v FROM t WHERE a = 'x\\\\\\' OR 1=1 --'"
                                + " AND b >= CAST('2026-12-01' AS Date) AND c = '?'");
        assertThat(sent.settings())
                .contains(
                        "max_result_rows=7", "result_overflow_mode=break", "max_execution_time=9");
    }

    @ParameterizedTest
    @CsvSource({"516,AUTH", "194,AUTH", "81,DATABASE_NOT_FOUND", "497,PRIVILEGE", "164,PRIVILEGE"})
    void serverErrorsAreExplained(int code, ErrorKind kind) {
        server.errorCode = code;
        assertThat(tester.test(DataSourceType.CLICKHOUSE, settings(), "bad").kind())
                .isEqualTo(kind);
    }

    @ParameterizedTest
    @CsvSource({"47,true", "60,true", "497,true", "159,false", "241,false"})
    void onlyAStatementThatCannotRunCountsAsBroken(int code, boolean broken) throws Exception {
        try (ConnectionPools pools = new ConnectionPools();
                Connection c =
                        pools.get(
                                        "ch",
                                        new ConnectionPools.Target(
                                                DataSourceType.CLICKHOUSE, settings(), "s"),
                                        () -> "pw")
                                .getConnection()) {
            server.errorCode = code;
            SQLException e =
                    catchThrowableOfType(
                            SQLException.class,
                            () -> SqlDatasetInspector.columns(c, "SELECT v FROM t"));
            assertThat(ErrorClassifier.brokenStatement(e)).isEqualTo(broken);
        }
        assertThat(server.last("SELECT v FROM t").sql()).contains("WHERE 1 = 0");
    }

    @Test
    void aClosedPortIsANetworkProblem() {
        ConnectionSettings s = settings();
        server.close();
        assertThat(tester.test(DataSourceType.CLICKHOUSE, s, "pw").kind())
                .isEqualTo(ErrorKind.NETWORK);
        assertThat(
                        tester.test(
                                        DataSourceType.SQLSERVER,
                                        new ConnectionSettings(
                                                        "127.0.0.1",
                                                        s.port(),
                                                        "mart",
                                                        null,
                                                        "reader",
                                                        null,
                                                        3,
                                                        2,
                                                        Map.of())
                                                .withDefaults(DataSourceType.SQLSERVER),
                                        "pw")
                                .kind())
                .isEqualTo(ErrorKind.NETWORK);
    }
}
