package io.staffos.app.store;

import io.staffos.metrics.CaliberChange;
import io.staffos.metrics.CompositeDefinition;
import io.staffos.metrics.DefaultPointer;
import io.staffos.metrics.Definition;
import io.staffos.metrics.MetricChangeStore;
import io.staffos.metrics.Replay;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.Polarity;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Caliber changes in metric_caliber_change, composite metrics in metric_definition and current
 * calibers in metric_default.
 */
@Component
public class JdbcMetricChangeStore implements MetricChangeStore {
    private static final String CHANGE =
            "caliber_id, metric_key, version, dataset, definition, reason, status, proposed_by,"
                + " proposed_at, submitted_at, reviewed_by, reviewed_at, review_comment, replay,"
                + " updated_at, tenant, replaced_caliber";
    private static final String DEFINITION =
            "metric_key, name, synonyms, description, domain, unit, format, polarity, owner,"
                    + " active, created_by, created_at, metric_type, tenant";
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final JsonMapper json = JsonMapper.builder().build();

    public JdbcMetricChangeStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<CaliberChange> changes() {
        return jdbc.sql(
                        "SELECT "
                                + CHANGE
                                + " FROM metric_caliber_change ORDER BY metric_key, version")
                .query(this::changeRow)
                .list();
    }

    @Override
    public List<CaliberChange> changes(String metric) {
        return jdbc.sql(
                        "SELECT "
                                + CHANGE
                                + " FROM metric_caliber_change WHERE metric_key = ? ORDER BY"
                                + " version")
                .param(metric)
                .query(this::changeRow)
                .list();
    }

    @Override
    public Optional<CaliberChange> change(String caliberId) {
        return jdbc.sql("SELECT " + CHANGE + " FROM metric_caliber_change WHERE caliber_id = ?")
                .param(caliberId)
                .query(this::changeRow)
                .optional();
    }

    @Override
    public void insert(CaliberChange c) {
        jdbc.sql(
                        "INSERT INTO metric_caliber_change ("
                                + CHANGE
                                + ")"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        c.caliberId(),
                        c.metric(),
                        c.version(),
                        c.dataset(),
                        json.writeValueAsString(c.definition()),
                        c.reason(),
                        c.status().name(),
                        c.proposedBy(),
                        Timestamp.from(c.proposedAt()),
                        timestamp(c.submittedAt()),
                        c.reviewedBy(),
                        timestamp(c.reviewedAt()),
                        c.reviewComment(),
                        replay(c.replay()),
                        Timestamp.from(c.updatedAt()),
                        c.tenant(),
                        c.replaces())
                .update();
    }

    @Override
    public boolean update(CaliberChange c, Instant expected) {
        return jdbc.sql(
                                "UPDATE metric_caliber_change SET definition = ?, reason = ?,"
                                    + " status = ?, submitted_at = ?, reviewed_by = ?, reviewed_at"
                                    + " = ?, review_comment = ?, replay = ?, updated_at = ?,"
                                    + " replaced_caliber = ? WHERE caliber_id = ? AND updated_at ="
                                    + " ?")
                        .params(
                                json.writeValueAsString(c.definition()),
                                c.reason(),
                                c.status().name(),
                                timestamp(c.submittedAt()),
                                c.reviewedBy(),
                                timestamp(c.reviewedAt()),
                                c.reviewComment(),
                                replay(c.replay()),
                                Timestamp.from(c.updatedAt()),
                                c.replaces(),
                                c.caliberId(),
                                Timestamp.from(expected))
                        .update()
                == 1;
    }

    @Override
    public boolean delete(String caliberId) {
        return jdbc.sql("DELETE FROM metric_caliber_change WHERE caliber_id = ?")
                        .param(caliberId)
                        .update()
                == 1;
    }

    @Override
    public List<CompositeDefinition> composites() {
        return jdbc.sql("SELECT " + DEFINITION + " FROM metric_definition ORDER BY metric_key")
                .query(this::definitionRow)
                .list();
    }

    @Override
    public void saveComposite(CompositeDefinition d) {
        Object[] values = {
            d.name(),
            json.writeValueAsString(d.synonyms()),
            d.description(),
            d.domain(),
            d.unit(),
            d.format(),
            d.polarity().name(),
            d.owner(),
            d.active(),
            d.createdBy(),
            Timestamp.from(d.createdAt()),
            d.type().name(),
            d.tenant(),
            d.key()
        };
        int n =
                jdbc.sql(
                                "UPDATE metric_definition SET name = ?, synonyms = ?, description ="
                                    + " ?, domain = ?, unit = ?, format = ?, polarity = ?, owner ="
                                    + " ?, active = ?, created_by = ?, created_at = ?, metric_type"
                                    + " = ?, tenant = ? WHERE metric_key = ?")
                        .params(values)
                        .update();
        if (n == 0) {
            jdbc.sql(
                            "INSERT INTO metric_definition (name, synonyms, description, domain,"
                                + " unit, format, polarity, owner, active, created_by, created_at,"
                                + " metric_type, tenant, metric_key) VALUES (?, ?, ?, ?, ?, ?, ?,"
                                + " ?, ?, ?, ?, ?, ?, ?)")
                    .params(values)
                    .update();
        }
    }

    @Override
    public void deleteComposite(String key) {
        jdbc.sql("DELETE FROM metric_definition WHERE metric_key = ?").param(key).update();
    }

    @Override
    public List<DefaultPointer> pointers() {
        return jdbc.sql(
                        "SELECT metric_key, caliber_id, changed_by, changed_at, reason FROM"
                                + " metric_default ORDER BY metric_key")
                .query((rs, i) ->
                        new DefaultPointer(
                                rs.getString(1),
                                rs.getString(2),
                                rs.getString(3),
                                rs.getTimestamp(4).toInstant(),
                                rs.getString(5)))
                .list();
    }

    @Override
    public void savePointer(DefaultPointer p) {
        Object[] values = {
            p.caliberId(), p.changedBy(), Timestamp.from(p.changedAt()), p.reason(), p.metric()
        };
        int n =
                jdbc.sql(
                                "UPDATE metric_default SET caliber_id = ?, changed_by = ?,"
                                        + " changed_at = ?, reason = ? WHERE metric_key = ?")
                        .params(values)
                        .update();
        if (n == 0) {
            jdbc.sql(
                            "INSERT INTO metric_default (caliber_id, changed_by, changed_at,"
                                    + " reason, metric_key) VALUES (?, ?, ?, ?, ?)")
                    .params(values)
                    .update();
        }
    }

    private CaliberChange changeRow(ResultSet rs, int row) throws SQLException {
        String replay = rs.getString(14);
        return new CaliberChange(
                rs.getString(1),
                rs.getString(2),
                rs.getInt(3),
                rs.getString(4),
                json.readValue(rs.getString(5), Definition.class),
                rs.getString(6),
                CaliberChange.Status.valueOf(rs.getString(7)),
                rs.getString(8),
                rs.getTimestamp(9).toInstant(),
                instant(rs.getTimestamp(10)),
                rs.getString(11),
                instant(rs.getTimestamp(12)),
                rs.getString(13),
                replay == null ? null : json.readValue(replay, Replay.class),
                rs.getTimestamp(15).toInstant(),
                rs.getString(16),
                rs.getString(17));
    }

    private CompositeDefinition definitionRow(ResultSet rs, int row) throws SQLException {
        return new CompositeDefinition(
                rs.getString(1),
                rs.getString(2),
                json.readValue(rs.getString(3), STRINGS),
                rs.getString(4),
                rs.getString(5),
                rs.getString(6),
                rs.getString(7),
                Polarity.valueOf(rs.getString(8)),
                rs.getString(9),
                rs.getBoolean(10),
                rs.getString(11),
                rs.getTimestamp(12).toInstant(),
                MetricType.valueOf(rs.getString(13)),
                rs.getString(14));
    }

    private @Nullable String replay(@Nullable Replay r) {
        return r == null ? null : json.writeValueAsString(r);
    }

    private static @Nullable Timestamp timestamp(@Nullable Instant at) {
        return at == null ? null : Timestamp.from(at);
    }

    private static @Nullable Instant instant(@Nullable Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
