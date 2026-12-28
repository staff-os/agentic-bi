package io.staffos.app.store;

import io.staffos.datasource.DataSourceRecord;
import io.staffos.freshness.FreshnessState;
import io.staffos.freshness.FreshnessStore;
import io.staffos.freshness.SyncFrequency;
import io.staffos.freshness.SyncRun;
import io.staffos.freshness.SyncSchedule;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Probe results in dataset_freshness, data versions in data_version, sync schedules in
 * datasource_sync_schedule, the latest sync in data_source_sync and sent notices in
 * freshness_notice.
 */
@Component
public class JdbcFreshnessStore implements FreshnessStore {
    private static final String STATE =
            "dataset, data_source, latest, checked_at, changed_at, notified_at, failures, error,"
                    + " attempted_at, latest_at";
    private static final String SCHEDULE =
            "tenant, data_source, enabled, at_time, frequency, every_hours, weekday, last_run,"
                    + " last_result, last_ok, updated_by, updated_at";
    private static final String RUN =
            "ds_key, state, automatic, started_by, started_at, finished_at, message, failures,"
                    + " failing_since, affected";
    private static final int MAX_MESSAGE = 500;

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcFreshnessStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<FreshnessState> find(String dataset) {
        return jdbc.sql("SELECT " + STATE + " FROM dataset_freshness WHERE dataset = ?")
                .param(dataset)
                .query(JdbcFreshnessStore::state)
                .optional();
    }

    @Override
    public List<FreshnessState> states() {
        return jdbc.sql("SELECT " + STATE + " FROM dataset_freshness ORDER BY dataset")
                .query(JdbcFreshnessStore::state)
                .list();
    }

    @Override
    public void save(FreshnessState s) {
        LocalDate latest = s.latest();
        LocalDateTime latestAt = s.latestAt();
        Object[] values = {
            s.dataSource(),
            latest == null ? null : Date.valueOf(latest),
            timestamp(s.checkedAt()),
            timestamp(s.changedAt()),
            timestamp(s.notifiedAt()),
            s.failures(),
            s.error(),
            timestamp(s.attemptedAt()),
            latestAt == null ? null : Timestamp.valueOf(latestAt),
            s.dataset()
        };
        int n =
                jdbc.sql(
                                "UPDATE dataset_freshness SET data_source = ?, latest = ?,"
                                    + " checked_at = ?, changed_at = ?, notified_at = ?, failures ="
                                    + " ?, error = ?, attempted_at = ?, latest_at = ? WHERE dataset"
                                    + " = ?")
                        .params(values)
                        .update();
        if (n == 0) {
            try {
                jdbc.sql(
                                "INSERT INTO dataset_freshness (data_source, latest, checked_at,"
                                    + " changed_at, notified_at, failures, error, attempted_at,"
                                    + " latest_at, dataset) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                        .params(values)
                        .update();
            } catch (DuplicateKeyException e) {
                save(s);
            }
        }
    }

    @Override
    public long version(String dataSource) {
        return jdbc.sql("SELECT version FROM data_version WHERE data_source = ?")
                .param(dataSource)
                .query(Long.class)
                .optional()
                .orElse(0L);
    }

    @Override
    public long bump(String dataSource) {
        int n =
                jdbc.sql("UPDATE data_version SET version = version + 1 WHERE data_source = ?")
                        .param(dataSource)
                        .update();
        if (n == 0) {
            try {
                jdbc.sql("INSERT INTO data_version (data_source, version) VALUES (?, 1)")
                        .param(dataSource)
                        .update();
            } catch (DuplicateKeyException e) {
                return bump(dataSource);
            }
        }
        return version(dataSource);
    }

    @Override
    public Optional<SyncSchedule> schedule(String tenant, String dataSource) {
        return jdbc.sql(
                        "SELECT "
                                + SCHEDULE
                                + " FROM datasource_sync_schedule WHERE tenant = ? AND data_source"
                                + " = ?")
                .params(tenant, dataSource)
                .query(JdbcFreshnessStore::schedule)
                .optional();
    }

    @Override
    public List<SyncSchedule> schedules() {
        return jdbc.sql(
                        "SELECT "
                                + SCHEDULE
                                + " FROM datasource_sync_schedule ORDER BY tenant, data_source")
                .query(JdbcFreshnessStore::schedule)
                .list();
    }

    @Override
    public void saveSchedule(SyncSchedule s) {
        Object[] values = {
            s.enabled(),
            s.at().toString(),
            s.frequency().unit().name(),
            s.frequency().everyHours(),
            s.frequency().weekday().getValue(),
            timestamp(s.lastRun()),
            s.lastResult(),
            s.lastOk(),
            s.updatedBy(),
            Timestamp.from(s.updatedAt()),
            s.tenant(),
            s.dataSource()
        };
        int n =
                jdbc.sql(
                                "UPDATE datasource_sync_schedule SET enabled = ?, at_time = ?,"
                                    + " frequency = ?, every_hours = ?, weekday = ?, last_run = ?,"
                                    + " last_result = ?, last_ok = ?, updated_by = ?, updated_at ="
                                    + " ? WHERE tenant = ? AND data_source = ?")
                        .params(values)
                        .update();
        if (n == 0) {
            jdbc.sql(
                            "INSERT INTO datasource_sync_schedule (enabled, at_time, frequency,"
                                + " every_hours, weekday, last_run, last_result, last_ok,"
                                + " updated_by, updated_at, tenant, data_source) VALUES (?, ?, ?,"
                                + " ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(values)
                    .update();
        }
    }

    @Override
    public List<SyncProgress> syncProgress(String tenant, @Nullable String key) {
        String sql =
                """
                SELECT r.ds_key, r.state, r.started_at
                FROM data_source_sync r JOIN data_source d ON d.ds_key = r.ds_key
                WHERE d.tenant IN (?, ?)
                """;
        var query =
                jdbc.sql(key == null ? sql : sql + " AND r.ds_key = ?")
                        .params(tenant, DataSourceRecord.ALL_TENANTS);
        if (key != null) {
            query.param(key);
        }
        return query.query((rs, row) ->
                        new SyncProgress(
                                rs.getString("ds_key"),
                                SyncRun.State.valueOf(rs.getString("state")),
                                rs.getTimestamp("started_at").toInstant()))
                .list();
    }

    @Override
    public Optional<SyncRun> syncRun(String dataSource) {
        return jdbc.sql("SELECT " + RUN + " FROM data_source_sync WHERE ds_key = ?")
                .param(dataSource)
                .query(this::run)
                .optional();
    }

    @Override
    public boolean claimSync(SyncRun r, Instant staleBefore) {
        int n =
                jdbc.sql(
                                "UPDATE data_source_sync SET state = ?, automatic = ?, started_by ="
                                        + " ?, started_at = ?, finished_at = NULL, message = NULL,"
                                        + " affected = '[]' WHERE ds_key = ? AND (state <> ? OR"
                                        + " started_at < ?)")
                        .params(
                                r.state().name(),
                                r.automatic(),
                                r.startedBy(),
                                Timestamp.from(r.startedAt()),
                                r.dataSource(),
                                SyncRun.State.RUNNING.name(),
                                Timestamp.from(staleBefore))
                        .update();
        if (n > 0) {
            return true;
        }
        try {
            jdbc.sql(
                            "INSERT INTO data_source_sync ("
                                    + RUN
                                    + ") VALUES (?, ?, ?, ?, ?, NULL, NULL, 0, NULL, '[]')")
                    .params(
                            r.dataSource(),
                            r.state().name(),
                            r.automatic(),
                            r.startedBy(),
                            Timestamp.from(r.startedAt()))
                    .update();
            return true;
        } catch (DataIntegrityViolationException e) {
            // Running already, or the data source was just deleted.
            return false;
        }
    }

    @Override
    public void finishSync(SyncRun r) {
        String message = r.message();
        jdbc.sql(
                        "UPDATE data_source_sync SET state = ?, finished_at = ?, message = ?,"
                            + " failures = ?, failing_since = ?, affected = ? WHERE ds_key = ? AND"
                            + " started_at = ?")
                .params(
                        r.state().name(),
                        timestamp(r.finishedAt()),
                        message == null || message.length() <= MAX_MESSAGE
                                ? message
                                : message.substring(0, MAX_MESSAGE),
                        r.failures(),
                        timestamp(r.failingSince()),
                        json.writeValueAsString(r.affected()),
                        r.dataSource(),
                        Timestamp.from(r.startedAt()))
                .update();
    }

    @Override
    public boolean claimNotice(String tenant, String dataset, LocalDate day, Instant at) {
        try {
            jdbc.sql(
                            "INSERT INTO freshness_notice (tenant, dataset, notice_day, created_at)"
                                    + " VALUES (?, ?, ?, ?)")
                    .params(tenant, dataset, Date.valueOf(day), Timestamp.from(at))
                    .update();
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    private static FreshnessState state(ResultSet rs, int row) throws SQLException {
        Date latest = rs.getDate("latest");
        Timestamp latestAt = rs.getTimestamp("latest_at");
        return new FreshnessState(
                rs.getString("dataset"),
                rs.getString("data_source"),
                latest == null ? null : latest.toLocalDate(),
                instant(rs.getTimestamp("checked_at")),
                instant(rs.getTimestamp("changed_at")),
                instant(rs.getTimestamp("notified_at")),
                rs.getInt("failures"),
                rs.getString("error"),
                instant(rs.getTimestamp("attempted_at")),
                latestAt == null ? null : latestAt.toLocalDateTime());
    }

    private SyncRun run(ResultSet rs, int row) throws SQLException {
        return new SyncRun(
                rs.getString("ds_key"),
                SyncRun.State.valueOf(rs.getString("state")),
                rs.getBoolean("automatic"),
                rs.getString("started_by"),
                rs.getTimestamp("started_at").toInstant(),
                instant(rs.getTimestamp("finished_at")),
                rs.getString("message"),
                rs.getInt("failures"),
                instant(rs.getTimestamp("failing_since")),
                json.readValue(
                        rs.getString("affected"), new TypeReference<List<SyncRun.Affected>>() {}));
    }

    private static SyncSchedule schedule(ResultSet rs, int row) throws SQLException {
        return new SyncSchedule(
                rs.getString("tenant"),
                rs.getString("data_source"),
                rs.getBoolean("enabled"),
                LocalTime.parse(rs.getString("at_time")),
                new SyncFrequency(
                        SyncFrequency.Unit.valueOf(rs.getString("frequency")),
                        rs.getInt("every_hours"),
                        DayOfWeek.of(rs.getInt("weekday"))),
                instant(rs.getTimestamp("last_run")),
                rs.getString("last_result"),
                rs.getBoolean("last_ok"),
                rs.getString("updated_by"),
                rs.getTimestamp("updated_at").toInstant());
    }

    private static @Nullable Timestamp timestamp(@Nullable Instant at) {
        return at == null ? null : Timestamp.from(at);
    }

    private static @Nullable Instant instant(@Nullable Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
