package io.staffos.app.store;

import io.staffos.query.result.ResultStore;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * PostgreSQL/H2-backed shared storage for {@link ResultStore} so downloads work across replicas.
 */
@Component
public class JdbcResultBackend implements ResultStore.Backend {
    private static final Logger LOG = LoggerFactory.getLogger(JdbcResultBackend.class);
    private static final Duration TTL = Duration.ofHours(2);

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Clock clock;

    public JdbcResultBackend(JdbcClient jdbc, JsonMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    @Override
    public void put(String id, ResultStore.Stored stored) {
        Instant now = clock.instant();
        Instant expires = now.plus(TTL);
        String payload = json.writeValueAsString(stored);
        try {
            jdbc.sql(
                            "INSERT INTO shared_result (result_id, owner_id, tenant, payload,"
                                    + " expires_at, created_at) VALUES (?, ?, ?, ?, ?, ?)")
                    .params(
                            id,
                            stored.owner(),
                            stored.tenant(),
                            payload,
                            Timestamp.from(expires),
                            Timestamp.from(now))
                    .update();
        } catch (DuplicateKeyException dup) {
            try {
                jdbc.sql(
                                "UPDATE shared_result SET owner_id=?, tenant=?, payload=?,"
                                        + " expires_at=? WHERE result_id=?")
                        .params(
                                stored.owner(),
                                stored.tenant(),
                                payload,
                                Timestamp.from(expires),
                                id)
                        .update();
            } catch (DataAccessException e) {
                LOG.warn("Failed to persist shared result {}; keeping local cache only", id, e);
            }
        } catch (DataAccessException e) {
            LOG.warn("Failed to persist shared result {}; keeping local cache only", id, e);
        }
    }

    @Override
    public Optional<ResultStore.Stored> find(String id) {
        try {
            return jdbc.sql(
                            "SELECT payload FROM shared_result WHERE result_id = ? AND expires_at >"
                                    + " ?")
                    .params(id, Timestamp.from(clock.instant()))
                    .query((rs, n) -> json.readValue(rs.getString(1), ResultStore.Stored.class))
                    .optional();
        } catch (DataAccessException e) {
            LOG.warn("Failed to read shared result {}", id, e);
            return Optional.empty();
        }
    }

    @Scheduled(fixedDelayString = "${bi.results.cleanup-interval:PT10M}")
    @SchedulerLock(name = "shared-result-cleanup", lockAtMostFor = "PT2M", lockAtLeastFor = "PT5S")
    public void purgeExpired() {
        jdbc.sql("DELETE FROM shared_result WHERE expires_at <= ?")
                .param(Timestamp.from(clock.instant()))
                .update();
    }
}
