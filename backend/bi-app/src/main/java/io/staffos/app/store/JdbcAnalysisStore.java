package io.staffos.app.store;

import io.staffos.analysis.AnalysisLayout;
import io.staffos.analysis.AnalysisRecord;
import io.staffos.analysis.AnalysisStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Saved analyses in saved_analysis, the layout as JSON. */
@Component
public class JdbcAnalysisStore implements AnalysisStore {
    private static final String COLUMNS =
            "id, tenant, owner, title, description, layout, shared, created_at, updated_at";

    private final JdbcClient jdbc;
    private final JsonMapper json = JsonMapper.builder().build();

    public JdbcAnalysisStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<AnalysisRecord> list(String tenant) {
        return jdbc.sql(
                        "SELECT "
                                + COLUMNS
                                + " FROM saved_analysis WHERE tenant = ? ORDER BY updated_at DESC")
                .param(tenant)
                .query(this::row)
                .list();
    }

    @Override
    public List<AnalysisRecord> all() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM saved_analysis ORDER BY id")
                .query(this::row)
                .list();
    }

    @Override
    public Optional<AnalysisRecord> get(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM saved_analysis WHERE id = ?")
                .param(id)
                .query(this::row)
                .optional();
    }

    @Override
    public void insert(AnalysisRecord r) {
        jdbc.sql("INSERT INTO saved_analysis (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        r.id(),
                        r.tenant(),
                        r.owner(),
                        r.title(),
                        r.description(),
                        json.writeValueAsString(r.layout()),
                        r.shared(),
                        Timestamp.from(r.createdAt()),
                        Timestamp.from(r.updatedAt()))
                .update();
    }

    @Override
    public boolean update(AnalysisRecord r, Instant expected) {
        return jdbc.sql(
                                "UPDATE saved_analysis SET title = ?, description = ?, layout = ?,"
                                    + " shared = ?, updated_at = ? WHERE id = ? AND updated_at = ?")
                        .params(
                                r.title(),
                                r.description(),
                                json.writeValueAsString(r.layout()),
                                r.shared(),
                                Timestamp.from(r.updatedAt()),
                                r.id(),
                                Timestamp.from(expected))
                        .update()
                == 1;
    }

    @Override
    public void delete(String id) {
        jdbc.sql("DELETE FROM saved_analysis WHERE id = ?").param(id).update();
    }

    private AnalysisRecord row(ResultSet rs, int n) throws SQLException {
        return new AnalysisRecord(
                rs.getString(1),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                json.readValue(rs.getString(6), AnalysisLayout.class),
                rs.getBoolean(7),
                rs.getTimestamp(8).toInstant(),
                rs.getTimestamp(9).toInstant());
    }
}
