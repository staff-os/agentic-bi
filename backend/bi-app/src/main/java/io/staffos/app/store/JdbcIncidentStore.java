package io.staffos.app.store;

import io.staffos.monitor.AlertIncident;
import io.staffos.monitor.AlertIncident.Handling;
import io.staffos.monitor.AlertIncident.Status;
import io.staffos.monitor.IncidentStore;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Alert anomalies in the metadata database. */
@Component
public class JdbcIncidentStore implements IncidentStore {
    private static final String COLUMNS =
            "id, tenant, item_id, user_id, member, subject, status, handling, note, started,"
                    + " latest, periods, figure, recovered, analyzed, created_at, updated_at";

    private final JdbcClient jdbc;

    public JdbcIncidentStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<AlertIncident> open(String itemId) {
        return jdbc.sql(
                        "SELECT "
                                + COLUMNS
                                + " FROM alert_incident WHERE item_id = ? AND status = 'OPEN'")
                .param(itemId)
                .query(JdbcIncidentStore::incident)
                .list();
    }

    @Override
    public List<AlertIncident> list(String tenant, String user, int limit) {
        return jdbc.sql(
                        "SELECT "
                                + COLUMNS
                                + " FROM alert_incident WHERE tenant = ? AND user_id = ? ORDER BY"
                                + " CASE WHEN status = 'OPEN' THEN 0 ELSE 1 END, created_at DESC,"
                                + " id FETCH FIRST ? ROWS ONLY")
                .params(tenant, user, limit)
                .query(JdbcIncidentStore::incident)
                .list();
    }

    @Override
    public Optional<AlertIncident> find(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM alert_incident WHERE id = ?")
                .param(id)
                .query(JdbcIncidentStore::incident)
                .optional();
    }

    @Override
    public void insert(AlertIncident i) {
        jdbc.sql(
                        "INSERT INTO alert_incident ("
                                + COLUMNS
                                + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        i.id(),
                        i.tenant(),
                        i.itemId(),
                        i.user(),
                        i.member(),
                        i.subject(),
                        i.status().name(),
                        i.handling().name(),
                        i.note(),
                        Date.valueOf(i.started()),
                        Date.valueOf(i.latest()),
                        i.periods(),
                        i.figure(),
                        date(i.recovered()),
                        i.analyzed(),
                        Timestamp.from(i.createdAt()),
                        Timestamp.from(i.updatedAt()))
                .update();
    }

    @Override
    public void progress(AlertIncident i) {
        jdbc.sql(
                        "UPDATE alert_incident SET status = ?, latest = ?, periods = ?, figure = ?,"
                                + " recovered = ?, analyzed = ?, updated_at = ? WHERE id = ?")
                .params(
                        i.status().name(),
                        Date.valueOf(i.latest()),
                        i.periods(),
                        i.figure(),
                        date(i.recovered()),
                        i.analyzed(),
                        Timestamp.from(i.updatedAt()),
                        i.id())
                .update();
    }

    @Override
    public void handle(AlertIncident i) {
        jdbc.sql("UPDATE alert_incident SET handling = ?, note = ?, updated_at = ? WHERE id = ?")
                .params(i.handling().name(), i.note(), Timestamp.from(i.updatedAt()), i.id())
                .update();
    }

    @Override
    public void deleteOf(String itemId) {
        jdbc.sql("DELETE FROM alert_incident WHERE item_id = ?").param(itemId).update();
    }

    @Override
    public void purge(Instant before) {
        jdbc.sql("DELETE FROM alert_incident WHERE status <> 'OPEN' AND updated_at < ?")
                .param(Timestamp.from(before))
                .update();
    }

    private static @Nullable Date date(@Nullable LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    private static AlertIncident incident(ResultSet rs, int row) throws SQLException {
        Date recovered = rs.getDate("recovered");
        return new AlertIncident(
                rs.getString("id"),
                rs.getString("tenant"),
                rs.getString("item_id"),
                rs.getString("user_id"),
                rs.getString("member"),
                rs.getString("subject"),
                Status.valueOf(rs.getString("status")),
                Handling.valueOf(rs.getString("handling")),
                rs.getString("note"),
                rs.getDate("started").toLocalDate(),
                rs.getDate("latest").toLocalDate(),
                rs.getInt("periods"),
                rs.getString("figure"),
                recovered == null ? null : recovered.toLocalDate(),
                rs.getBoolean("analyzed"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
