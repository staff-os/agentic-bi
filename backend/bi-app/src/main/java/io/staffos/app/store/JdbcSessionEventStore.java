package io.staffos.app.store;

import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Event log in the session_event table. Sequence numbers come from the table, so a client that
 * reconnects to any instance replays from its last event id. Live subscriptions are local to the
 * instance; a reconnect to another instance catches up from the table.
 */
@Component
public class JdbcSessionEventStore implements SessionEventStore {
  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
  private final JdbcClient jdbc;
  private final JsonMapper json;
  private final Clock clock;
  private final Map<String, List<Consumer<SessionEvent>>> listeners = new ConcurrentHashMap<>();
  private final Map<String, Object> locks = new ConcurrentHashMap<>();

  public JdbcSessionEventStore(JdbcClient jdbc, JsonMapper json, Clock clock) {
    this.jdbc = jdbc;
    this.json = json;
    this.clock = clock;
  }

  @Override
  public SessionEvent append(String sessionId, String type, Map<String, Object> payload) {
    String body = json.writeValueAsString(payload);
    SessionEvent event;
    synchronized (locks.computeIfAbsent(sessionId, k -> new Object())) {
      event = insert(sessionId, type, payload, body, 0);
    }
    for (Consumer<SessionEvent> l : listeners.getOrDefault(sessionId, List.of())) {
      l.accept(event);
    }
    return event;
  }

  private SessionEvent insert(
      String sessionId, String type, Map<String, Object> payload, String body, int attempt) {
    long seq =
        jdbc.sql("SELECT COALESCE(MAX(seq), 0) + 1 FROM session_event WHERE session_id = ?")
            .param(sessionId)
            .query(Long.class)
            .single();
    var at = clock.instant();
    try {
      jdbc.sql(
              "INSERT INTO session_event (session_id, seq, type, payload, created_at) VALUES (?, ?, ?, ?, ?)")
          .params(sessionId, seq, type, body, Timestamp.from(at))
          .update();
    } catch (DuplicateKeyException e) {
      if (attempt >= 5) {
        throw e;
      }
      return insert(sessionId, type, payload, body, attempt + 1);
    }
    return new SessionEvent(sessionId, seq, type, payload, at);
  }

  @Override
  public List<SessionEvent> after(String sessionId, long afterSeq) {
    return jdbc.sql(
            "SELECT session_id, seq, type, payload, created_at FROM session_event"
                + " WHERE session_id = ? AND seq > ? ORDER BY seq")
        .params(sessionId, afterSeq)
        .query((rs, n) ->
            new SessionEvent(
                rs.getString("session_id"),
                rs.getLong("seq"),
                rs.getString("type"),
                json.readValue(rs.getString("payload"), MAP),
                rs.getTimestamp("created_at").toInstant()))
        .list();
  }

  @Override
  public AutoCloseable subscribe(String sessionId, Consumer<SessionEvent> listener) {
    List<Consumer<SessionEvent>> l =
        listeners.computeIfAbsent(sessionId, k -> new CopyOnWriteArrayList<>());
    l.add(listener);
    return () -> l.remove(listener);
  }

  @Override
  public void deleteSession(String sessionId) {
    jdbc.sql("DELETE FROM session_event WHERE session_id = ?").param(sessionId).update();
    locks.remove(sessionId);
  }
}
