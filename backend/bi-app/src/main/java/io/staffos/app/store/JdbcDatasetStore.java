package io.staffos.app.store;

import io.staffos.modeling.DatasetRecord;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.DatasetStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Modeled datasets in the dataset_model table; draft and published versions are JSON. */
@Component
public class JdbcDatasetStore implements DatasetStore {
    private static final String COLUMNS =
            "ds_key, tenant, name, data_source, draft, published, published_version, published_at,"
                    + " published_by, status, last_error, created_by, created_at, updated_by,"
                    + " updated_at, version";
    private static final int MAX_ERROR = 2000;

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcDatasetStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public List<DatasetRecord> list(String tenant) {
        return jdbc.sql(
                        "SELECT "
                                + COLUMNS
                                + " FROM dataset_model WHERE tenant = ? OR tenant = '*' OR ? = '*'"
                                + " ORDER BY name")
                .params(tenant, tenant)
                .query(this::record)
                .list();
    }

    @Override
    public Optional<DatasetRecord> find(String key) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM dataset_model WHERE ds_key = ?")
                .param(key)
                .query(this::record)
                .optional();
    }

    @Override
    public void insert(DatasetRecord r) {
        jdbc.sql(
                        "INSERT INTO dataset_model ("
                                + COLUMNS
                                + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        r.key(),
                        r.tenant(),
                        r.draft().name(),
                        r.draft().dataSource(),
                        json.writeValueAsString(r.draft()),
                        toJson(r.published()),
                        r.publishedVersion(),
                        timestamp(r.publishedAt()),
                        r.publishedBy(),
                        r.status().name(),
                        truncate(r.lastError()),
                        r.createdBy(),
                        Timestamp.from(r.createdAt()),
                        r.updatedBy(),
                        Timestamp.from(r.updatedAt()),
                        r.version())
                .update();
    }

    @Override
    public boolean update(DatasetRecord r) {
        return jdbc.sql(
                                "UPDATE dataset_model SET name = ?, draft = ?, published = ?,"
                                    + " published_version = ?, published_at = ?, published_by = ?,"
                                    + " status = ?, last_error = ?, updated_by = ?, updated_at = ?,"
                                    + " version = ? WHERE ds_key = ? AND version = ?")
                        .params(
                                r.draft().name(),
                                json.writeValueAsString(r.draft()),
                                toJson(r.published()),
                                r.publishedVersion(),
                                timestamp(r.publishedAt()),
                                r.publishedBy(),
                                r.status().name(),
                                truncate(r.lastError()),
                                r.updatedBy(),
                                Timestamp.from(r.updatedAt()),
                                r.version() + 1,
                                r.key(),
                                r.version())
                        .update()
                == 1;
    }

    @Override
    public void delete(String key) {
        jdbc.sql("DELETE FROM dataset_model WHERE ds_key = ?").param(key).update();
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void insertPlanned(DatasetRecord row) {
        insert(row);
        jdbc.sql("UPDATE dataset_model SET from_plan=TRUE WHERE ds_key=? AND tenant=?")
                .params(row.key(), row.tenant())
                .update();
    }

    @Override
    public boolean fromPlan(String key) {
        return jdbc.sql("SELECT from_plan FROM dataset_model WHERE ds_key=?")
                .param(key)
                .query(Boolean.class)
                .optional()
                .orElse(false);
    }

    private DatasetRecord record(ResultSet rs, int n) throws SQLException {
        String published = rs.getString("published");
        Timestamp publishedAt = rs.getTimestamp("published_at");
        return new DatasetRecord(
                rs.getString("ds_key"),
                rs.getString("tenant"),
                json.readValue(rs.getString("draft"), DatasetSpec.class),
                published == null ? null : json.readValue(published, DatasetSpec.class),
                rs.getInt("published_version"),
                publishedAt == null ? null : publishedAt.toInstant(),
                rs.getString("published_by"),
                DatasetRecord.Status.valueOf(rs.getString("status")),
                rs.getString("last_error"),
                rs.getString("created_by"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getString("updated_by"),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getLong("version"));
    }

    private @Nullable String toJson(@Nullable DatasetSpec spec) {
        return spec == null ? null : json.writeValueAsString(spec);
    }

    private static @Nullable Timestamp timestamp(@Nullable Instant at) {
        return at == null ? null : Timestamp.from(at);
    }

    private static @Nullable String truncate(@Nullable String s) {
        return s == null || s.length() <= MAX_ERROR ? s : s.substring(0, MAX_ERROR);
    }
}
