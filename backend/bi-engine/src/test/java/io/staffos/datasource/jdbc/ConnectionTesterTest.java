package io.staffos.datasource.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.ErrorKind;
import io.staffos.datasource.TestResult;
import java.net.ServerSocket;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Network failures against local sockets, with the real MySQL driver. */
class ConnectionTesterTest {
    private final ConnectionTester tester =
            new ConnectionTester(
                    new HostPolicy(List.of("blocked.example"), true), Clock.systemUTC());

    private static ConnectionSettings mysql(String host, int port, int timeout) {
        return new ConnectionSettings(
                        host, port, "sales", null, "reader", null, timeout, 2, Map.of())
                .withDefaults(DataSourceType.MYSQL);
    }

    @Test
    void aClosedPortIsANetworkFailure() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        TestResult r = tester.test(DataSourceType.MYSQL, mysql("127.0.0.1", port, 2), "pw");
        assertThat(r.ok()).isFalse();
        assertThat(r.kind()).isEqualTo(ErrorKind.NETWORK);
        assertThat(r.title()).isEqualTo("网络不通");
        assertThat(r.detail()).isNotBlank();
    }

    @Test
    void aServerThatNeverAnswersTimesOutWithinTheLimit() throws Exception {
        try (ServerSocket silent = new ServerSocket(0)) {
            long start = System.nanoTime();
            TestResult r =
                    tester.test(
                            DataSourceType.MYSQL,
                            mysql("127.0.0.1", silent.getLocalPort(), 1),
                            "pw");
            long seconds = Duration.ofNanos(System.nanoTime() - start).toSeconds();
            assertThat(r.kind()).isEqualTo(ErrorKind.TIMEOUT);
            assertThat(seconds).isLessThan(8);
        }
    }

    @Test
    void blockedAndUnknownHostsAreRefusedBeforeConnecting() {
        assertThat(
                        tester.test(DataSourceType.MYSQL, mysql("blocked.example", 3306, 2), "pw")
                                .kind())
                .isEqualTo(ErrorKind.BLOCKED);
        assertThat(tester.test(DataSourceType.MYSQL, mysql("169.254.169.254", 80, 2), "pw").kind())
                .isEqualTo(ErrorKind.BLOCKED);
        assertThat(tester.test(DataSourceType.MYSQL, mysql("nohost.invalid", 3306, 2), "pw").kind())
                .isEqualTo(ErrorKind.NETWORK);
    }

    @Test
    void longDriverMessagesAreTrimmed() {
        TestResult r =
                TestResult.failure(
                        ErrorKind.UNKNOWN, "x".repeat(800), 1, Clock.systemUTC().instant());
        assertThat(r.detail()).hasSize(501);
    }
}
