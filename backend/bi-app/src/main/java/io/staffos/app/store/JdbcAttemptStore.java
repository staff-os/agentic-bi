package io.staffos.app.store;

import io.staffos.governance.security.AttemptStore;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Failed sign-in counts in the {@code login_attempt} table. */
@Component
public class JdbcAttemptStore implements AttemptStore {
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public JdbcAttemptStore(JdbcClient jdbc, PlatformTransactionManager manager, Clock clock) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(manager);
        this.clock = clock;
    }

    private record Count(int failures, Instant start, @Nullable Instant lockedUntil) {}

    @Override
    public Optional<Duration> take(String bucket, int limit, Duration window) {
        try {
            return count(bucket, limit, window);
        } catch (DuplicateKeyException e) {
            // Someone else counted the bucket's first attempt at the same moment; the row exists
            // now.
            return count(bucket, limit, window);
        }
    }

    private Optional<Duration> count(String bucket, int limit, Duration window) {
        Duration wait =
                transaction.execute(status -> {
                    Instant now = clock.instant();
                    Count c =
                            jdbc.sql(
                                            "SELECT failures, window_start, locked_until FROM"
                                                    + " login_attempt WHERE bucket = ? FOR UPDATE")
                                    .param(bucket)
                                    .query((rs, row) -> {
                                        Timestamp locked = rs.getTimestamp("locked_until");
                                        return new Count(
                                                rs.getInt("failures"),
                                                rs.getTimestamp("window_start").toInstant(),
                                                locked == null ? null : locked.toInstant());
                                    })
                                    .optional()
                                    .orElse(null);
                    Instant locked = c == null ? null : c.lockedUntil();
                    if (locked != null && locked.isAfter(now)) {
                        return Duration.between(now, locked);
                    }
                    boolean fresh =
                            c == null || locked != null || !c.start().plus(window).isAfter(now);
                    int failures = fresh ? 1 : c.failures() + 1;
                    Timestamp start = Timestamp.from(fresh ? now : c.start());
                    Timestamp lock = failures >= limit ? Timestamp.from(now.plus(window)) : null;
                    if (c == null) {
                        jdbc.sql(
                                        "INSERT INTO login_attempt (bucket, failures, window_start,"
                                                + " locked_until) VALUES (?, ?, ?, ?)")
                                .params(bucket, failures, start, lock)
                                .update();
                    } else {
                        jdbc.sql(
                                        "UPDATE login_attempt SET failures = ?, window_start = ?,"
                                                + " locked_until = ? WHERE bucket = ?")
                                .params(failures, start, lock, bucket)
                                .update();
                    }
                    return Duration.ZERO;
                });
        return wait == null || wait.isZero() ? Optional.empty() : Optional.of(wait);
    }

    @Override
    public void giveBack(String bucket) {
        jdbc.sql(
                        "UPDATE login_attempt SET failures = failures - 1, locked_until = NULL"
                                + " WHERE bucket = ? AND failures > 0")
                .param(bucket)
                .update();
    }

    @Override
    public void clear(String bucket) {
        jdbc.sql("DELETE FROM login_attempt WHERE bucket = ?").param(bucket).update();
    }

    @Override
    public Map<String, Instant> locks() {
        Map<String, Instant> out = new HashMap<>();
        jdbc.sql("SELECT bucket, locked_until FROM login_attempt WHERE locked_until > ?")
                .param(Timestamp.from(clock.instant()))
                .query(rs -> {
                    out.put(rs.getString("bucket"), rs.getTimestamp("locked_until").toInstant());
                });
        return out;
    }

    @Override
    public void purge(Duration window) {
        Instant now = clock.instant();
        jdbc.sql(
                        "DELETE FROM login_attempt WHERE window_start < ?"
                                + " AND (locked_until IS NULL OR locked_until < ?)")
                .params(Timestamp.from(now.minus(window)), Timestamp.from(now))
                .update();
    }
}
