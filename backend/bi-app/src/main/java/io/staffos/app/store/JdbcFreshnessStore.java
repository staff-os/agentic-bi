package io.staffos.app.store;

import io.staffos.freshness.FreshnessState;
import io.staffos.freshness.FreshnessStore;
import io.staffos.freshness.JoinKeyState;
import io.staffos.freshness.SyncSchedule;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Probe results in dataset_freshness, data versions in data_version, sync schedules in
 * datasource_sync_schedule and sent notices in freshness_notice.
 */
@Component
public class JdbcFreshnessStore implements FreshnessStore {
  private static final String STATE =
      "dataset, data_source, latest, checked_at, changed_at, notified_at, failures, error,"
          + " attempted_at";
  private static final String SCHEDULE =
      "tenant, data_source, enabled, at_time, last_run, last_result, last_ok, updated_by,"
          + " updated_at";

  private final JdbcClient jdbc;

  public JdbcFreshnessStore(JdbcClient jdbc) {
    this.jdbc = jdbc;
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
    Object[] values = {
      s.dataSource(),
      latest == null ? null : Date.valueOf(latest),
      timestamp(s.checkedAt()),
      timestamp(s.changedAt()),
      timestamp(s.notifiedAt()),
      s.failures(),
      s.error(),
      timestamp(s.attemptedAt()),
      s.dataset()
    };
    int n =
        jdbc.sql(
                "UPDATE dataset_freshness SET data_source = ?, latest = ?, checked_at = ?,"
                    + " changed_at = ?, notified_at = ?, failures = ?, error = ?, attempted_at = ?"
                    + " WHERE dataset = ?")
            .params(values)
            .update();
    if (n == 0) {
      try {
        jdbc.sql(
                "INSERT INTO dataset_freshness (data_source, latest, checked_at, changed_at,"
                    + " notified_at, failures, error, attempted_at, dataset)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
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
  public Optional<JoinKeyState> joinKeys(String dataset) {
    return jdbc.sql(
            "SELECT dataset, repeated, checked_at, attempted_at FROM dataset_join_key"
                + " WHERE dataset = ?")
        .param(dataset)
        .query((rs, n) ->
            new JoinKeyState(
                rs.getString("dataset"),
                rs.getString("repeated").lines().toList(),
                instant(rs.getTimestamp("checked_at")),
                rs.getTimestamp("attempted_at").toInstant()))
        .optional();
  }

  @Override
  public void save(JoinKeyState s) {
    Object[] values = {
      String.join("\n", s.repeated()),
      timestamp(s.checkedAt()),
      timestamp(s.attemptedAt()),
      s.dataset()
    };
    int n =
        jdbc.sql(
                "UPDATE dataset_join_key SET repeated = ?, checked_at = ?, attempted_at = ?"
                    + " WHERE dataset = ?")
            .params(values)
            .update();
    if (n == 0) {
      try {
        jdbc.sql(
                "INSERT INTO dataset_join_key (repeated, checked_at, attempted_at, dataset)"
                    + " VALUES (?, ?, ?, ?)")
            .params(values)
            .update();
      } catch (DuplicateKeyException e) {
        save(s);
      }
    }
  }

  @Override
  public Optional<SyncSchedule> schedule(String tenant, String dataSource) {
    return jdbc.sql(
            "SELECT "
                + SCHEDULE
                + " FROM datasource_sync_schedule WHERE tenant = ? AND data_source = ?")
        .params(tenant, dataSource)
        .query(JdbcFreshnessStore::schedule)
        .optional();
  }

  @Override
  public List<SyncSchedule> schedules() {
    return jdbc.sql(
            "SELECT " + SCHEDULE + " FROM datasource_sync_schedule ORDER BY tenant, data_source")
        .query(JdbcFreshnessStore::schedule)
        .list();
  }

  @Override
  public void saveSchedule(SyncSchedule s) {
    Object[] values = {
      s.enabled(),
      s.at().toString(),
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
                "UPDATE datasource_sync_schedule SET enabled = ?, at_time = ?, last_run = ?,"
                    + " last_result = ?, last_ok = ?, updated_by = ?, updated_at = ?"
                    + " WHERE tenant = ? AND data_source = ?")
            .params(values)
            .update();
    if (n == 0) {
      jdbc.sql(
              "INSERT INTO datasource_sync_schedule (enabled, at_time, last_run, last_result,"
                  + " last_ok, updated_by, updated_at, tenant, data_source)"
                  + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
          .params(values)
          .update();
    }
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
    return new FreshnessState(
        rs.getString("dataset"),
        rs.getString("data_source"),
        latest == null ? null : latest.toLocalDate(),
        instant(rs.getTimestamp("checked_at")),
        instant(rs.getTimestamp("changed_at")),
        instant(rs.getTimestamp("notified_at")),
        rs.getInt("failures"),
        rs.getString("error"),
        instant(rs.getTimestamp("attempted_at")));
  }

  private static SyncSchedule schedule(ResultSet rs, int row) throws SQLException {
    return new SyncSchedule(
        rs.getString("tenant"),
        rs.getString("data_source"),
        rs.getBoolean("enabled"),
        LocalTime.parse(rs.getString("at_time")),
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
