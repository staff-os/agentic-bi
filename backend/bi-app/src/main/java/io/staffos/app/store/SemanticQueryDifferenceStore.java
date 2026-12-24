package io.staffos.app.store;

import io.staffos.query.protocol.SemanticQueryDifference.ChangeEntry;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tenant-isolated store for sanitized {@link io.staffos.query.protocol.SemanticQueryDifference}
 * signals.
 */
@Repository
public class SemanticQueryDifferenceStore {
  private static final TypeReference<List<ChangeEntry>> CHANGE_LIST = new TypeReference<>() {};

  private final JdbcTemplate jdbc;
  private final JsonMapper json;

  public SemanticQueryDifferenceStore(JdbcTemplate jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  public record DifferencePattern(
      String signature,
      String datasetKey,
      long occurrences,
      long distinctUsers,
      List<ChangeEntry> changes,
      Instant latestAt) {}

  public void record(
      String tenant,
      @Nullable String sessionId,
      String datasetKey,
      String signature,
      List<ChangeEntry> changes,
      String recordedBy,
      Instant recordedAt) {
    jdbc.update(
        """
        INSERT INTO semantic_query_difference (
          tenant, session_id, dataset_key, signature, changes_json, recorded_by, recorded_at
        ) VALUES (?, ?, ?, ?, ?, ?, ?)
        """,
        tenant,
        sessionId,
        datasetKey,
        signature,
        json.writeValueAsString(changes),
        recordedBy,
        Timestamp.from(recordedAt));
  }

  /** Aggregates recurring structural edit patterns within a tenant since {@code since}. */
  public List<DifferencePattern> aggregatePatterns(String tenant, Instant since, int limit) {
    return jdbc.query(
        """
        SELECT signature,
               MAX(dataset_key) AS dataset_key,
               COUNT(*) AS occurrences,
               COUNT(DISTINCT recorded_by) AS distinct_users,
               MAX(changes_json) AS changes_json,
               MAX(recorded_at) AS latest_at
        FROM semantic_query_difference
        WHERE tenant = ? AND recorded_at >= ?
        GROUP BY signature
        ORDER BY occurrences DESC, latest_at DESC
        LIMIT ?
        """,
        (rs, rowNum) -> {
          Timestamp ts = rs.getTimestamp("latest_at");
          String raw = rs.getString("changes_json");
          return new DifferencePattern(
              rs.getString("signature"),
              rs.getString("dataset_key"),
              rs.getLong("occurrences"),
              rs.getLong("distinct_users"),
              raw == null ? List.of() : json.readValue(raw, CHANGE_LIST),
              ts == null ? Instant.EPOCH : ts.toInstant());
        },
        tenant,
        Timestamp.from(since),
        limit);
  }
}
