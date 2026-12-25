package io.staffos.app.store;

import io.staffos.query.protocol.SemanticQueryDifference.ChangeEntry;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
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

    /** 一种编辑方式：编辑内容、数据集和所用指标都相同。 */
    public record PatternId(String signature, String datasetKey, String metrics) {}

    public record DifferencePattern(
            String signature,
            String datasetKey,
            String metrics,
            long occurrences,
            long distinctUsers,
            List<ChangeEntry> changes,
            Instant latestAt) {}

    public record Review(
            PatternId id,
            String state,
            String reviewedBy,
            Instant reviewedAt,
            List<ChangeEntry> changes) {}

    public void record(
            String tenant,
            @Nullable String sessionId,
            String datasetKey,
            String signature,
            String metrics,
            List<ChangeEntry> changes,
            String recordedBy,
            Instant recordedAt) {
        jdbc.update(
                """
                INSERT INTO semantic_query_difference (
                  tenant, session_id, dataset_key, signature, metrics, changes_json, recorded_by, recorded_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                tenant,
                sessionId,
                datasetKey,
                signature,
                metrics,
                json.writeValueAsString(changes),
                recordedBy,
                Timestamp.from(recordedAt));
    }

    /** 汇总 {@code since} 之后尚未处理的编辑方式；已处理的只统计处理之后的记录。 */
    public List<DifferencePattern> aggregatePatterns(String tenant, Instant since, int limit) {
        return jdbc.query(
                """
                SELECT d.signature, d.dataset_key, d.metrics,
                       COUNT(*) AS occurrences,
                       COUNT(DISTINCT d.recorded_by) AS distinct_users,
                       MAX(d.changes_json) AS changes_json,
                       MAX(d.recorded_at) AS latest_at
                FROM semantic_query_difference d
                LEFT JOIN semantic_query_difference_review r
                  ON r.tenant = d.tenant AND r.signature = d.signature
                 AND r.dataset_key = d.dataset_key AND r.metrics = d.metrics
                WHERE d.tenant = ? AND d.recorded_at >= ?
                  AND (r.state IS NULL OR (r.state = 'HANDLED' AND d.recorded_at > r.reviewed_at))
                GROUP BY d.signature, d.dataset_key, d.metrics
                ORDER BY occurrences DESC, latest_at DESC
                LIMIT ?
                """,
                (rs, rowNum) ->
                        new DifferencePattern(
                                rs.getString("signature"),
                                rs.getString("dataset_key"),
                                rs.getString("metrics"),
                                rs.getLong("occurrences"),
                                rs.getLong("distinct_users"),
                                changes(rs.getString("changes_json")),
                                instant(rs.getTimestamp("latest_at"))),
                tenant,
                Timestamp.from(since),
                limit);
    }

    public boolean exists(String tenant, PatternId id) {
        Integer n =
                jdbc.queryForObject(
                        """
                        SELECT COUNT(*) FROM semantic_query_difference
                        WHERE tenant = ? AND signature = ? AND dataset_key = ? AND metrics = ?
                        """,
                        Integer.class,
                        tenant,
                        id.signature(),
                        id.datasetKey(),
                        id.metrics());
        return n != null && n > 0;
    }

    @Transactional
    public void review(String tenant, PatternId id, String state, String by, Instant at) {
        reopen(tenant, id);
        jdbc.update(
                """
                INSERT INTO semantic_query_difference_review (
                  tenant, signature, dataset_key, metrics, state, reviewed_by, reviewed_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                tenant,
                id.signature(),
                id.datasetKey(),
                id.metrics(),
                state,
                by,
                Timestamp.from(at));
    }

    public void reopen(String tenant, PatternId id) {
        jdbc.update(
                """
                DELETE FROM semantic_query_difference_review
                WHERE tenant = ? AND signature = ? AND dataset_key = ? AND metrics = ?
                """,
                tenant,
                id.signature(),
                id.datasetKey(),
                id.metrics());
    }

    /** 最近处理过的编辑方式。 */
    public List<Review> reviews(String tenant, int limit) {
        return jdbc.query(
                """
                SELECT r.signature, r.dataset_key, r.metrics, r.state, r.reviewed_by, r.reviewed_at,
                       (SELECT MAX(d.changes_json) FROM semantic_query_difference d
                        WHERE d.tenant = r.tenant AND d.signature = r.signature
                          AND d.dataset_key = r.dataset_key AND d.metrics = r.metrics) AS changes_json
                FROM semantic_query_difference_review r
                WHERE r.tenant = ?
                ORDER BY r.reviewed_at DESC
                LIMIT ?
                """,
                (rs, rowNum) ->
                        new Review(
                                new PatternId(
                                        rs.getString("signature"),
                                        rs.getString("dataset_key"),
                                        rs.getString("metrics")),
                                rs.getString("state"),
                                rs.getString("reviewed_by"),
                                instant(rs.getTimestamp("reviewed_at")),
                                changes(rs.getString("changes_json"))),
                tenant,
                limit);
    }

    private List<ChangeEntry> changes(@Nullable String raw) {
        return raw == null ? List.of() : json.readValue(raw, CHANGE_LIST);
    }

    private static Instant instant(@Nullable Timestamp ts) {
        return ts == null ? Instant.EPOCH : ts.toInstant();
    }
}
