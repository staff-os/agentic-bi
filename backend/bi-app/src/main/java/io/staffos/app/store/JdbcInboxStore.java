package io.staffos.app.store;

import io.staffos.monitor.InboxMessage;
import io.staffos.monitor.InboxStore;
import io.staffos.monitor.MonitorCodec;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Inbox messages in inbox_message; the unique dedup key keeps repeats out. */
@Component
public class JdbcInboxStore implements InboxStore {
    private static final String COLUMNS =
            "id, tenant, user_id, kind, item_id, dedup_key, title, body, created_at, read_at";

    private final JdbcClient jdbc;
    private final MonitorCodec codec;

    public JdbcInboxStore(JdbcClient jdbc, MonitorCodec codec) {
        this.jdbc = jdbc;
        this.codec = codec;
    }

    @Override
    public boolean add(InboxMessage m) {
        try {
            jdbc.sql(
                            "INSERT INTO inbox_message ("
                                    + COLUMNS
                                    + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(
                            m.id(),
                            m.tenant(),
                            m.user(),
                            m.kind().name(),
                            m.itemId(),
                            m.dedupKey(),
                            m.title(),
                            codec.writeBody(m.body()),
                            Timestamp.from(m.createdAt()),
                            m.readAt() == null ? null : Timestamp.from(m.readAt()))
                    .update();
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    @Override
    public List<InboxMessage> list(
            String tenant,
            String user,
            InboxMessage.@Nullable Kind kind,
            boolean unreadOnly,
            int limit) {
        String k = kind == null ? "*" : kind.name();
        return jdbc.sql(
                        "SELECT "
                                + COLUMNS
                                + " FROM inbox_message WHERE tenant = ? AND user_id = ? AND (kind ="
                                + " ? OR ? = '*')"
                                + (unreadOnly ? " AND read_at IS NULL" : "")
                                + " ORDER BY created_at DESC, id DESC FETCH FIRST ? ROWS ONLY")
                .params(tenant, user, k, k, limit)
                .query(this::message)
                .list();
    }

    @Override
    public int unread(String tenant, String user) {
        return jdbc.sql(
                        "SELECT COUNT(*) FROM inbox_message WHERE tenant = ? AND user_id = ? AND"
                                + " read_at IS NULL")
                .params(tenant, user)
                .query(Integer.class)
                .single();
    }

    @Override
    public boolean markRead(String tenant, String user, String id, Instant at) {
        int found =
                jdbc.sql(
                                "SELECT COUNT(*) FROM inbox_message WHERE id = ? AND tenant = ? AND"
                                        + " user_id = ?")
                        .params(id, tenant, user)
                        .query(Integer.class)
                        .single();
        if (found == 0) {
            return false;
        }
        jdbc.sql(
                        "UPDATE inbox_message SET read_at = ? WHERE id = ? AND tenant = ? AND"
                                + " user_id = ? AND read_at IS NULL")
                .params(Timestamp.from(at), id, tenant, user)
                .update();
        return true;
    }

    @Override
    public boolean markUnread(String tenant, String user, String id) {
        return jdbc.sql(
                                "UPDATE inbox_message SET read_at = NULL WHERE id = ? AND tenant ="
                                        + " ? AND user_id = ?")
                        .params(id, tenant, user)
                        .update()
                > 0;
    }

    @Override
    public int markAllRead(String tenant, String user, Instant at) {
        return jdbc.sql(
                        "UPDATE inbox_message SET read_at = ? WHERE tenant = ? AND user_id = ?"
                                + " AND read_at IS NULL")
                .params(Timestamp.from(at), tenant, user)
                .update();
    }

    @Override
    public int purge(Instant before) {
        return jdbc.sql("DELETE FROM inbox_message WHERE created_at < ?")
                .param(Timestamp.from(before))
                .update();
    }

    private InboxMessage message(ResultSet rs, int row) throws SQLException {
        Timestamp read = rs.getTimestamp("read_at");
        return new InboxMessage(
                rs.getString("id"),
                rs.getString("tenant"),
                rs.getString("user_id"),
                InboxMessage.Kind.valueOf(rs.getString("kind")),
                rs.getString("item_id"),
                rs.getString("dedup_key"),
                rs.getString("title"),
                codec.readBody(rs.getString("body")),
                rs.getTimestamp("created_at").toInstant(),
                read == null ? null : read.toInstant());
    }
}
