package io.staffos.app.store;

import io.staffos.monitor.MonitorCodec;
import io.staffos.monitor.MonitorItem;
import io.staffos.monitor.MonitorRun;
import io.staffos.monitor.MonitorStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Subscriptions and alert rules in monitor_item, their runs in monitor_run. */
@Component
public class JdbcMonitorStore implements MonitorStore {
    private static final String COLUMNS =
            "id, tenant, owner, kind, name, spec, enabled, paused_reason, failures, last_fired,"
                    + " created_at, updated_at, version";
    private static final String RUN_COLUMNS =
            "id, item_id, fired_at, manual, status, summary, detail, created_at";

    private final JdbcClient jdbc;
    private final MonitorCodec codec;

    public JdbcMonitorStore(JdbcClient jdbc, MonitorCodec codec) {
        this.jdbc = jdbc;
        this.codec = codec;
    }

    @Override
    public List<MonitorItem> list(String tenant) {
        return jdbc.sql(
                        "SELECT "
                                + COLUMNS
                                + " FROM monitor_item WHERE tenant = ? OR ? = '*' ORDER BY"
                                + " created_at")
                .params(tenant, tenant)
                .query(this::item)
                .list();
    }

    @Override
    public Optional<MonitorItem> find(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM monitor_item WHERE id = ?")
                .param(id)
                .query(this::item)
                .optional();
    }

    @Override
    public void insert(MonitorItem i) {
        jdbc.sql(
                        "INSERT INTO monitor_item ("
                                + COLUMNS
                                + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        i.id(),
                        i.tenant(),
                        i.owner(),
                        i.kind().name(),
                        i.name(),
                        codec.write(i.spec()),
                        i.enabled(),
                        i.pausedReason(),
                        i.failures(),
                        timestamp(i.lastFired()),
                        Timestamp.from(i.createdAt()),
                        Timestamp.from(i.updatedAt()),
                        i.version())
                .update();
    }

    @Override
    public Optional<MonitorItem> update(MonitorItem i) {
        int changed =
                jdbc.sql(
                                "UPDATE monitor_item SET name = ?, spec = ?, enabled = ?,"
                                    + " paused_reason = ?, failures = ?, last_fired = ?, updated_at"
                                    + " = ?, version = ? WHERE id = ? AND version = ?")
                        .params(
                                i.name(),
                                codec.write(i.spec()),
                                i.enabled(),
                                i.pausedReason(),
                                i.failures(),
                                timestamp(i.lastFired()),
                                Timestamp.from(i.updatedAt()),
                                i.version() + 1,
                                i.id(),
                                i.version())
                        .update();
        return changed == 1 ? find(i.id()) : Optional.empty();
    }

    @Override
    @Transactional
    public void delete(String id) {
        jdbc.sql("DELETE FROM monitor_run WHERE item_id = ?").param(id).update();
        jdbc.sql("DELETE FROM monitor_item WHERE id = ?").param(id).update();
    }

    @Override
    @Transactional
    public void addRun(MonitorRun r) {
        jdbc.sql("INSERT INTO monitor_run (" + RUN_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        r.id(),
                        r.itemId(),
                        Timestamp.from(r.firedAt()),
                        r.manual(),
                        r.status().name(),
                        r.summary(),
                        codec.writeResults(r.recipients()),
                        Timestamp.from(r.createdAt()))
                .update();
        // Keep the latest runs only.
        List<String> old =
                jdbc.sql(
                                "SELECT id FROM monitor_run WHERE item_id = ? ORDER BY created_at"
                                        + " DESC, id DESC")
                        .param(r.itemId())
                        .query(String.class)
                        .list();
        for (String id : old.subList(Math.min(KEEP_RUNS, old.size()), old.size())) {
            jdbc.sql("DELETE FROM monitor_run WHERE id = ?").param(id).update();
        }
    }

    @Override
    public List<MonitorRun> runs(String itemId, int limit) {
        return jdbc.sql(
                        "SELECT "
                                + RUN_COLUMNS
                                + " FROM monitor_run WHERE item_id = ? ORDER BY created_at DESC, id"
                                + " DESC FETCH FIRST ? ROWS ONLY")
                .params(itemId, limit)
                .query(this::run)
                .list();
    }

    private MonitorItem item(ResultSet rs, int row) throws SQLException {
        return new MonitorItem(
                rs.getString("id"),
                rs.getString("tenant"),
                rs.getString("owner"),
                rs.getString("name"),
                codec.read(rs.getString("spec")),
                rs.getBoolean("enabled"),
                rs.getString("paused_reason"),
                rs.getInt("failures"),
                instant(rs.getTimestamp("last_fired")),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getLong("version"));
    }

    private MonitorRun run(ResultSet rs, int row) throws SQLException {
        return new MonitorRun(
                rs.getString("id"),
                rs.getString("item_id"),
                rs.getTimestamp("fired_at").toInstant(),
                rs.getBoolean("manual"),
                MonitorRun.Status.valueOf(rs.getString("status")),
                rs.getString("summary"),
                codec.readResults(rs.getString("detail")),
                rs.getTimestamp("created_at").toInstant());
    }

    private static @Nullable Timestamp timestamp(@Nullable Instant at) {
        return at == null ? null : Timestamp.from(at);
    }

    private static @Nullable Instant instant(@Nullable Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
