package io.staffos.app.store;

import io.staffos.dashboard.DashboardCodec;
import io.staffos.dashboard.DashboardRecord;
import io.staffos.dashboard.DashboardSpec;
import io.staffos.dashboard.DashboardStore;
import io.staffos.dashboard.DashboardVersion;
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

/**
 * Dashboards in the dashboard table and what each publish showed in dashboard_version; content is
 * JSON.
 */
@Component
public class JdbcDashboardStore implements DashboardStore {
    private static final String COLUMNS =
            "id, tenant, owner, title, visibility, draft, published, published_version,"
                    + " published_at, published_by, status, created_at, updated_by, updated_at,"
                    + " version";

    private final JdbcClient jdbc;
    private final DashboardCodec codec;

    public JdbcDashboardStore(JdbcClient jdbc, DashboardCodec codec) {
        this.jdbc = jdbc;
        this.codec = codec;
    }

    @Override
    public List<DashboardRecord> list(String tenant) {
        return jdbc.sql(
                        "SELECT "
                                + COLUMNS
                                + " FROM dashboard WHERE tenant = ? OR ? = '*' ORDER BY updated_at"
                                + " DESC")
                .params(tenant, tenant)
                .query(this::record)
                .list();
    }

    @Override
    public Optional<DashboardRecord> find(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM dashboard WHERE id = ?")
                .param(id)
                .query(this::record)
                .optional();
    }

    @Override
    public void insert(DashboardRecord r) {
        jdbc.sql(
                        "INSERT INTO dashboard ("
                                + COLUMNS
                                + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        r.id(),
                        r.tenant(),
                        r.owner(),
                        r.draft().title(),
                        r.visibility().name(),
                        codec.write(r.draft()),
                        toJson(r.published()),
                        r.publishedVersion(),
                        timestamp(r.publishedAt()),
                        r.publishedBy(),
                        r.status().name(),
                        Timestamp.from(r.createdAt()),
                        r.updatedBy(),
                        Timestamp.from(r.updatedAt()),
                        r.version())
                .update();
    }

    @Override
    public boolean update(DashboardRecord r) {
        return jdbc.sql(
                                "UPDATE dashboard SET title = ?, visibility = ?, draft = ?,"
                                    + " published = ?, published_version = ?, published_at = ?,"
                                    + " published_by = ?, status = ?, updated_by = ?, updated_at ="
                                    + " ?, version = ? WHERE id = ? AND version = ?")
                        .params(
                                r.draft().title(),
                                r.visibility().name(),
                                codec.write(r.draft()),
                                toJson(r.published()),
                                r.publishedVersion(),
                                timestamp(r.publishedAt()),
                                r.publishedBy(),
                                r.status().name(),
                                r.updatedBy(),
                                Timestamp.from(r.updatedAt()),
                                r.version() + 1,
                                r.id(),
                                r.version())
                        .update()
                == 1;
    }

    @Override
    @Transactional
    public boolean publish(DashboardRecord r, DashboardVersion v, int keep) {
        // The row lock taken by the update keeps concurrent publishes of one dashboard in order.
        if (!update(r)) {
            return false;
        }
        jdbc.sql(
                        "INSERT INTO dashboard_version (dashboard_id, version_no, content,"
                                + " published_by, published_at) VALUES (?, ?, ?, ?, ?)")
                .params(
                        r.id(),
                        v.number(),
                        codec.write(v.content()),
                        v.publishedBy(),
                        Timestamp.from(v.publishedAt()))
                .update();
        jdbc.sql("DELETE FROM dashboard_version WHERE dashboard_id = ? AND version_no <= ?")
                .params(r.id(), v.number() - keep)
                .update();
        return true;
    }

    @Override
    public List<DashboardVersion> versions(String id) {
        return jdbc.sql(
                        "SELECT version_no, content, published_by, published_at FROM"
                            + " dashboard_version WHERE dashboard_id = ? ORDER BY version_no DESC")
                .param(id)
                .query(this::version)
                .list();
    }

    @Override
    public Optional<DashboardVersion> version(String id, int number) {
        return jdbc.sql(
                        "SELECT version_no, content, published_by, published_at FROM"
                                + " dashboard_version WHERE dashboard_id = ? AND version_no = ?")
                .params(id, number)
                .query(this::version)
                .optional();
    }

    private DashboardVersion version(ResultSet rs, int n) throws SQLException {
        return new DashboardVersion(
                rs.getInt("version_no"),
                codec.read(rs.getString("content")),
                rs.getString("published_by"),
                rs.getTimestamp("published_at").toInstant());
    }

    /** The history goes with the dashboard (ON DELETE CASCADE). */
    @Override
    public void delete(String id) {
        jdbc.sql("DELETE FROM dashboard WHERE id = ?").param(id).update();
    }

    private DashboardRecord record(ResultSet rs, int n) throws SQLException {
        String published = rs.getString("published");
        Timestamp publishedAt = rs.getTimestamp("published_at");
        return new DashboardRecord(
                rs.getString("id"),
                rs.getString("tenant"),
                rs.getString("owner"),
                DashboardRecord.Visibility.valueOf(rs.getString("visibility")),
                codec.read(rs.getString("draft")),
                published == null ? null : codec.read(published),
                rs.getInt("published_version"),
                publishedAt == null ? null : publishedAt.toInstant(),
                rs.getString("published_by"),
                DashboardRecord.Status.valueOf(rs.getString("status")),
                rs.getTimestamp("created_at").toInstant(),
                rs.getString("updated_by"),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getLong("version"));
    }

    private @Nullable String toJson(@Nullable DashboardSpec spec) {
        return spec == null ? null : codec.write(spec);
    }

    private static @Nullable Timestamp timestamp(@Nullable Instant at) {
        return at == null ? null : Timestamp.from(at);
    }
}
