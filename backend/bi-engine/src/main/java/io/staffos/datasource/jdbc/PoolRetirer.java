package io.staffos.datasource.jdbc;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Closes connection pools that were replaced, once the queries running on them are done. Closing a
 * Hikari pool aborts its active connections, so a replaced pool first stays open for a grace period
 * (callers may have looked it up but not borrowed a connection yet) and then until it is idle. A
 * pool that never becomes idle is closed at the limit.
 */
public final class PoolRetirer implements AutoCloseable {
    private static final Duration GRACE = Duration.ofSeconds(5);
    private static final Duration LIMIT = Duration.ofMinutes(10);
    private static final long POLL_MILLIS = 200;

    private final Duration grace;
    private final Duration limit;
    private final Set<HikariDataSource> retiring = ConcurrentHashMap.newKeySet();

    public PoolRetirer() {
        this(GRACE, LIMIT);
    }

    PoolRetirer(Duration grace, Duration limit) {
        this.grace = grace;
        this.limit = limit;
    }

    /** Closes the pool in the background when nothing uses it any more. */
    public void retire(HikariDataSource pool) {
        retiring.add(pool);
        Thread.ofVirtual().name("retire-" + pool.getPoolName()).start(() -> drain(pool));
    }

    private void drain(HikariDataSource pool) {
        long start = System.nanoTime();
        try {
            Thread.sleep(grace);
            while (!pool.isClosed() && busy(pool) && System.nanoTime() - start < limit.toNanos()) {
                Thread.sleep(POLL_MILLIS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.close();
            retiring.remove(pool);
        }
    }

    private static boolean busy(HikariDataSource pool) {
        HikariPoolMXBean state = pool.getHikariPoolMXBean();
        return state != null
                && (state.getActiveConnections() > 0 || state.getThreadsAwaitingConnection() > 0);
    }

    /** Closes the pools still waiting at once, for shutdown. */
    @Override
    public void close() {
        retiring.forEach(HikariDataSource::close);
        retiring.clear();
    }
}
