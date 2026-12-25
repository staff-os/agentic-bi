package io.staffos.app.store;

import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceStore;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.SyncSummary;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.TestResult;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Data sources in the data_source tables; settings, tests and syncs are JSON columns. */
@Component
public class JdbcDataSourceStore implements DataSourceStore {
    private static final String COLUMNS =
            "ds_key, tenant, name, description, type, settings, secret, built_in, status,"
                + " last_test, last_sync, created_by, created_at, updated_by, updated_at, version";
    private static final int MAX_REMARKS = 1000;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final TransactionTemplate tx;

    private final SharedSemantics semantics;
    private final FileSources files;

    public JdbcDataSourceStore(
            JdbcClient jdbc,
            JsonMapper json,
            TransactionTemplate tx,
            SharedSemantics semantics,
            FileSources files) {
        this.semantics = semantics;
        this.files = files;
        this.jdbc = jdbc;
        this.json = json;
        this.tx = tx;
    }

    @Override
    public List<DataSourceRecord> list(String tenant) {
        return jdbc.sql(
                        "SELECT "
                                + COLUMNS
                                + " FROM data_source WHERE tenant = ? OR tenant = ? ORDER BY"
                                + " built_in DESC, name")
                .params(tenant, DataSourceRecord.ALL_TENANTS)
                .query(this::record)
                .list();
    }

    @Override
    public Optional<DataSourceRecord> find(String key) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM data_source WHERE ds_key = ?")
                .param(key)
                .query(this::record)
                .optional();
    }

    @Override
    public void insert(DataSourceRecord r) {
        jdbc.sql(
                        "INSERT INTO data_source ("
                                + COLUMNS
                                + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        r.key(),
                        r.tenant(),
                        r.name(),
                        r.description(),
                        r.type().name(),
                        json.writeValueAsString(r.settings()),
                        r.secret(),
                        r.builtIn(),
                        r.status().name(),
                        toJson(r.lastTest()),
                        toJson(r.lastSync()),
                        r.createdBy(),
                        Timestamp.from(r.createdAt()),
                        r.updatedBy(),
                        Timestamp.from(r.updatedAt()),
                        r.version())
                .update();
    }

    @Override
    public boolean update(DataSourceRecord r, long expectedVersion) {
        return jdbc.sql(
                                "UPDATE data_source SET name = ?, description = ?, settings = ?,"
                                    + " secret = ?, status = ?, last_test = ?, updated_by = ?,"
                                    + " updated_at = ?, version = ? WHERE ds_key = ? AND version ="
                                    + " ?")
                        .params(
                                r.name(),
                                r.description(),
                                json.writeValueAsString(r.settings()),
                                r.secret(),
                                r.status().name(),
                                toJson(r.lastTest()),
                                r.updatedBy(),
                                Timestamp.from(r.updatedAt()),
                                r.version(),
                                r.key(),
                                expectedVersion)
                        .update()
                == 1;
    }

    @Override
    public void delete(String key) {
        var token =
                jdbc.sql("SELECT token FROM file_source WHERE ds_key=?")
                        .param(key)
                        .query(String.class)
                        .optional();
        Runnable remove =
                () -> {
                    jdbc.sql("DELETE FROM data_source_table WHERE ds_key = ?").param(key).update();
                    // Or a source created later under the same key would inherit the schedule.
                    jdbc.sql("DELETE FROM datasource_sync_schedule WHERE data_source = ?")
                            .param(key)
                            .update();
                    jdbc.sql("DELETE FROM data_source WHERE ds_key = ?").param(key).update();
                };
        if (token.isPresent()) {
            semantics.deleteFile(key, tx, remove);
            files.evict(token.get());
        } else {
            tx.executeWithoutResult(s -> remove.run());
        }
    }

    @Override
    public void saveTest(String key, TestResult result) {
        jdbc.sql("UPDATE data_source SET status = ?, last_test = ? WHERE ds_key = ?")
                .params(
                        (result.ok() ? DataSourceRecord.Status.OK : DataSourceRecord.Status.FAILED)
                                .name(),
                        toJson(result),
                        key)
                .update();
    }

    @Override
    public void replaceTables(String key, List<TableMeta> tables, SyncSummary summary) {
        tx.executeWithoutResult(s -> {
            jdbc.sql("DELETE FROM data_source_table WHERE ds_key = ?").param(key).update();
            for (TableMeta t : tables) {
                jdbc.sql(
                                "INSERT INTO data_source_table (ds_key, schema_name, table_name,"
                                    + " table_type, remarks, columns) VALUES (?, ?, ?, ?, ?, ?)")
                        .params(
                                key,
                                t.schema(),
                                t.name(),
                                t.type(),
                                truncate(t.remarks()),
                                json.writeValueAsString(t.columns()))
                        .update();
            }
            jdbc.sql("UPDATE data_source SET last_sync = ? WHERE ds_key = ?")
                    .params(toJson(summary), key)
                    .update();
        });
    }

    @Override
    public List<TableMeta> tables(String key) {
        return jdbc.sql(
                        "SELECT schema_name, table_name, table_type, remarks, columns FROM"
                                + " data_source_table WHERE ds_key = ? ORDER BY schema_name,"
                                + " table_name")
                .param(key)
                .query(this::table)
                .list();
    }

    @Override
    public Optional<TableMeta> table(String key, String schema, String name) {
        return jdbc.sql(
                        "SELECT schema_name, table_name, table_type, remarks, columns FROM"
                                + " data_source_table WHERE ds_key = ? AND schema_name = ? AND"
                                + " table_name = ?")
                .params(key, schema, name)
                .query(this::table)
                .optional();
    }

    private TableMeta table(ResultSet rs, int n) throws SQLException {
        return new TableMeta(
                rs.getString("schema_name"),
                rs.getString("table_name"),
                rs.getString("table_type"),
                rs.getString("remarks"),
                json.readValue(
                        rs.getString("columns"), new TypeReference<List<TableMeta.Column>>() {}));
    }

    private DataSourceRecord record(ResultSet rs, int n) throws SQLException {
        String test = rs.getString("last_test");
        String sync = rs.getString("last_sync");
        return new DataSourceRecord(
                rs.getString("ds_key"),
                rs.getString("tenant"),
                rs.getString("name"),
                rs.getString("description"),
                DataSourceType.valueOf(rs.getString("type")),
                json.readValue(rs.getString("settings"), ConnectionSettings.class),
                rs.getString("secret"),
                rs.getBoolean("built_in"),
                DataSourceRecord.Status.valueOf(rs.getString("status")),
                test == null ? null : json.readValue(test, TestResult.class),
                sync == null ? null : json.readValue(sync, SyncSummary.class),
                rs.getString("created_by"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getString("updated_by"),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getLong("version"));
    }

    private @Nullable String toJson(@Nullable Object o) {
        return o == null ? null : json.writeValueAsString(o);
    }

    private static @Nullable String truncate(@Nullable String s) {
        return s == null || s.length() <= MAX_REMARKS ? s : s.substring(0, MAX_REMARKS);
    }
}
