package io.staffos.datasource.jdbc;

import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.ErrorKind;
import io.staffos.datasource.TestResult;
import java.net.UnknownHostException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;

/**
 * Opens one connection with the given settings, checks it answers, and reports the database product
 * and version, or a classified failure. The whole test is bounded by the connect timeout plus a
 * margin, whatever the driver does.
 */
public final class ConnectionTester implements AutoCloseable {
    private static final int VALID_CHECK_SECONDS = 5;
    private static final Duration MARGIN = Duration.ofSeconds(3);

    private final HostPolicy hosts;
    private final Clock clock;
    private final VendorDrivers drivers;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public ConnectionTester(HostPolicy hosts, Clock clock) {
        this(hosts, clock, VendorDrivers.none());
    }

    /**
     * @param drivers drivers the deployment provides
     */
    public ConnectionTester(HostPolicy hosts, Clock clock, VendorDrivers drivers) {
        this.hosts = hosts;
        this.clock = clock;
        this.drivers = drivers;
    }

    /** Whether there is a driver to connect with. */
    public boolean supports(DataSourceType type) {
        return type.available() && (!type.needsDriver() || drivers.installed(type));
    }

    /** Tests settings that were validated with {@link JdbcUrls#validate}. */
    public TestResult test(DataSourceType type, ConnectionSettings s, String password) {
        long start = System.nanoTime();
        if (type.needsHost()) {
            try {
                if (!hosts.allows(s.hostName())) {
                    return TestResult.failure(
                            ErrorKind.BLOCKED,
                            "Host " + s.hostName() + " is blocked",
                            millis(start),
                            clock.instant());
                }
            } catch (UnknownHostException e) {
                return TestResult.failure(
                        ErrorKind.NETWORK,
                        "Unknown host " + s.hostName(),
                        millis(start),
                        clock.instant());
            }
        }
        JdbcAdapter adapter = JdbcAdapter.of(type);
        String url = adapter.url(s);
        Properties props = JdbcUrls.properties(type, s, password);
        Duration limit = Duration.ofSeconds(s.timeoutSeconds()).plus(MARGIN);
        return run(
                () -> {
                    Connection c =
                            type.needsDriver()
                                    ? drivers.connect(type, url, props)
                                    : DriverManager.getConnection(url, props);
                    try {
                        adapter.session().verify(c, s);
                        return c;
                    } catch (SQLException e) {
                        c.close();
                        throw e;
                    }
                },
                limit,
                start);
    }

    /** Tests an existing pool (built-in sources configured in the deployment). */
    public TestResult test(DataSource ds, Duration limit) {
        return run(ds::getConnection, limit, System.nanoTime());
    }

    private TestResult run(Opener opener, Duration limit, long start) {
        Future<TestResult> f = executor.submit(() -> probe(opener, start));
        try {
            return f.get(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            return TestResult.failure(
                    ErrorKind.TIMEOUT,
                    "No answer within " + limit.toSeconds() + "s",
                    millis(start),
                    clock.instant());
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            return TestResult.failure(
                    ErrorClassifier.classify(cause),
                    message(cause),
                    millis(start),
                    clock.instant());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return TestResult.failure(
                    ErrorKind.UNKNOWN, "Interrupted", millis(start), clock.instant());
        }
    }

    private TestResult probe(Opener opener, long start) throws SQLException {
        try (Connection c = opener.open()) {
            c.setReadOnly(true);
            if (!c.isValid(VALID_CHECK_SECONDS)) {
                return TestResult.failure(
                        ErrorKind.UNKNOWN,
                        "The connection did not answer",
                        millis(start),
                        clock.instant());
            }
            DatabaseMetaData md = c.getMetaData();
            return TestResult.success(
                    md.getDatabaseProductName(),
                    md.getDatabaseProductVersion(),
                    millis(start),
                    clock.instant());
        }
    }

    private static String message(Throwable t) {
        StringBuilder sb = new StringBuilder(String.valueOf(t.getMessage()));
        Throwable cause = t.getCause();
        if (cause != null && cause != t && cause.getMessage() != null) {
            sb.append(" (").append(cause.getMessage()).append(')');
        }
        return sb.toString();
    }

    private static long millis(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }

    @FunctionalInterface
    private interface Opener {
        Connection open() throws SQLException;
    }
}
