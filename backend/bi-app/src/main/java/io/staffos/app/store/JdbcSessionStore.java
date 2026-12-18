package io.staffos.app.store;

import io.staffos.agent.Session;
import io.staffos.agent.SessionStore;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Sessions in the chat_session table. */
@Component
public class JdbcSessionStore implements SessionStore {
  private final JdbcClient jdbc;

  public JdbcSessionStore(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void save(Session s) {
    jdbc.sql(
            "INSERT INTO chat_session (id, tenant, owner, title, created_at) VALUES (?, ?, ?, ?, ?)")
        .params(s.id(), s.tenant(), s.owner(), s.title(), Timestamp.from(s.createdAt()))
        .update();
  }

  @Override
  public Optional<Session> find(String id) {
    return jdbc.sql(
            "SELECT id, tenant, owner, title, created_at, pinned FROM chat_session WHERE id = ?")
        .param(id)
        .query(JdbcSessionStore::row)
        .optional();
  }

  @Override
  public List<Session> byOwner(String tenant, String owner) {
    return jdbc.sql(
            "SELECT id, tenant, owner, title, created_at, pinned FROM chat_session"
                + " WHERE tenant = ? AND owner = ? ORDER BY pinned DESC, created_at DESC")
        .params(tenant, owner)
        .query(JdbcSessionStore::row)
        .list();
  }

  private static Session row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
    return new Session(
        rs.getString("id"),
        rs.getString("tenant"),
        rs.getString("owner"),
        rs.getString("title"),
        rs.getTimestamp("created_at").toInstant(),
        rs.getBoolean("pinned"));
  }

  @Override
  public void update(Session s) {
    jdbc.sql("UPDATE chat_session SET title = ?, pinned = ? WHERE id = ?")
        .params(s.title(), s.pinned(), s.id())
        .update();
  }

  @Override
  public void delete(String id) {
    jdbc.sql("DELETE FROM chat_session WHERE id = ?").param(id).update();
  }
}
