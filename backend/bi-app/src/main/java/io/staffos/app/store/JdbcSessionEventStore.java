package io.staffos.app.store;

import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 在本机立即推送会话事件，轮询其他实例提交的增量。 */
@Component
public class JdbcSessionEventStore implements SessionEventStore {
  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
  private static final String EVENT =
      "SELECT session_id, seq, type, payload, created_at FROM session_event";
  private final JdbcClient jdbc;
  private final JsonMapper json;
  private final Clock clock;
  private final Map<String, Feed> listeners = new ConcurrentHashMap<>();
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
    Feed feed = listeners.get(sessionId);
    if (feed != null) {
      feed.notifyLocal(event);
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
    return jdbc.sql(EVENT + " WHERE session_id = ? AND seq > ? ORDER BY seq")
        .params(sessionId, afterSeq)
        .query(this::event)
        .list();
  }

  @Override
  public Optional<SessionEvent> find(String sessionId, long seq) {
    return jdbc.sql(EVENT + " WHERE session_id = ? AND seq = ?")
        .params(sessionId, seq)
        .query(this::event)
        .optional();
  }

  private SessionEvent event(ResultSet rs, int n) throws SQLException {
    return new SessionEvent(
        rs.getString("session_id"),
        rs.getLong("seq"),
        rs.getString("type"),
        json.readValue(rs.getString("payload"), MAP),
        rs.getTimestamp("created_at").toInstant());
  }

  @Override
  public AutoCloseable subscribe(String sessionId, Consumer<SessionEvent> listener) {
    listeners.compute(
        sessionId,
        (id, existing) -> {
          var feed = existing == null ? new Feed(id) : existing;
          feed.clients.add(listener);
          return feed;
        });
    return () ->
        listeners.computeIfPresent(
            sessionId,
            (id, feed) -> {
              feed.clients.remove(listener);
              return feed.clients.isEmpty() ? null : feed;
            });
  }

  @org.springframework.scheduling.annotation.Scheduled(fixedDelayString = "${BI_SESSION_POLL:PT2S}")
  public void poll() {
    listeners.values().forEach(Feed::catchUp);
  }

  private final class Feed {
    private final String sessionId;
    private final List<Consumer<SessionEvent>> clients = new CopyOnWriteArrayList<>();
    private long cursor;

    private Feed(String sessionId) {
      this.sessionId = sessionId;
      cursor =
          jdbc.sql("SELECT COALESCE(MAX(seq),0) FROM session_event WHERE session_id=?")
              .param(sessionId)
              .query(Long.class)
              .single();
    }

    private synchronized void notifyLocal(SessionEvent e) {
      if (e.seq() == cursor + 1) {
        publish(e);
      } else if (e.seq() > cursor) {
        catchUp();
      }
    }

    private synchronized void catchUp() {
      for (var e : after(sessionId, cursor)) {
        publish(e);
      }
    }

    private void publish(SessionEvent event) {
      cursor = event.seq();
      for (var client : clients) {
        client.accept(event);
      }
    }
  }

  @Override
  public void deleteSession(String sessionId) {
    jdbc.sql("DELETE FROM session_event WHERE session_id = ?").param(sessionId).update();
    listeners.remove(sessionId);
    locks.remove(sessionId);
  }
}
