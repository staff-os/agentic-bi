package io.staffos.app.store;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.Turn;
import io.staffos.app.diagnostics.Diagnostics;
import io.staffos.app.intelligence.GapLedger;
import io.staffos.app.intelligence.HintRuntime;
import io.staffos.common.Ids;
import io.staffos.common.OperationContext;
import io.staffos.query.result.QueryResult;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 在本机立即推送会话事件，轮询其他实例提交的增量。 */
@Component
public class JdbcSessionEventStore implements SessionEventStore {
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
    private final JdbcClient jdbc;
    private final @Nullable Diagnostics diagnostics;
    private final JsonMapper json;
    private final Clock clock;
    private final @Nullable GapLedger gaps;
    private final @Nullable HintRuntime runtime;
    private static final System.Logger LOG =
            System.getLogger(JdbcSessionEventStore.class.getName());
    private static final int LOCK_STRIPES = 64;
    private final Map<String, Feed> listeners = new ConcurrentHashMap<>();
    private final ReentrantLock[] writeLocks = new ReentrantLock[LOCK_STRIPES];

    public JdbcSessionEventStore(JdbcClient jdbc, JsonMapper json, Clock clock) {
        this(jdbc, json, clock, null, null, null);
    }

    @Autowired
    public JdbcSessionEventStore(
            JdbcClient jdbc,
            JsonMapper json,
            Clock clock,
            @Nullable GapLedger gaps,
            @Nullable HintRuntime runtime,
            @Nullable Diagnostics diagnostics) {
        this.diagnostics = diagnostics;
        this.runtime = runtime;
        this.gaps = gaps;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        for (int i = 0; i < LOCK_STRIPES; i++) {
            writeLocks[i] = new ReentrantLock();
        }
    }

    @Override
    public SessionEvent append(String sessionId, String type, Map<String, Object> payload) {
        boolean evidence =
                (type.equals(EventType.ANSWER) && payload.get("result") instanceof QueryResult)
                        || (type.equals(EventType.REPORT) && payload.containsKey("stepLineages"));
        if (evidence) {
            payload = new java.util.LinkedHashMap<>(payload);
            payload.put("evidenceId", Ids.newId("ev"));
        }
        String body = json.writeValueAsString(payload);
        SessionEvent event;
        ReentrantLock lock = writeLocks[Math.floorMod(sessionId.hashCode(), LOCK_STRIPES)];
        lock.lock();
        try {
            var receipt =
                    diagnostics == null ? null : diagnostics.prepare(sessionId, type, payload);
            String summary = receipt == null ? null : receipt.encoded();
            var content = payload;
            event =
                    OperationContext.measure(
                            OperationContext.Stage.PERSIST,
                            () -> insert(sessionId, type, content, body, summary, 0));
            if (receipt != null && summary != null) {
                receipt.commit().run();
            }
            if (evidence) {
                event = registerEvidence(event);
            }
        } finally {
            lock.unlock();
        }
        if (gaps != null) {
            try {
                gaps.observe(event);
            } catch (RuntimeException ex) {
                LOG.log(System.Logger.Level.WARNING, "知识缺口事件登记失败，保留原会话");
            }
        }
        Feed feed = listeners.get(sessionId);
        if (feed != null) {
            feed.notifyLocal(event);
        }
        return event;
    }

    /** 随原事件级联删除。证据登记失败时保留普通问数，并标明无法核对。 */
    private SessionEvent registerEvidence(SessionEvent event) {
        var payload = event.payload();
        var execution = payload.get("result") instanceof QueryResult r ? r.executedAt() : null;
        try {
            int saved =
                    jdbc.sql(
                                    """
                                    INSERT INTO answer_evidence(tenant,id,owner,parent_id,event_seq,parent_kind,executed_at,served_at)
                                    SELECT tenant,?,owner,id,?,?,?,? FROM chat_session WHERE id=?
                                    """)
                            .params(
                                    payload.get("evidenceId"),
                                    event.seq(),
                                    event.type(),
                                    execution == null ? null : Timestamp.from(execution),
                                    Timestamp.from(java.time.Instant.now()),
                                    event.sessionId())
                            .update();
            if (saved == 1) {
                return event;
            }
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "未能登记答案核对依据");
        }
        var fallback = new java.util.LinkedHashMap<>(payload);
        fallback.remove("evidenceId");
        fallback.put("evidenceUnavailable", true);
        jdbc.sql("UPDATE session_event SET payload=? WHERE session_id=? AND seq=?")
                .params(json.writeValueAsString(fallback), event.sessionId(), event.seq())
                .update();
        return new SessionEvent(
                event.sessionId(),
                event.seq(),
                event.type(),
                fallback,
                event.at(),
                event.operationId());
    }

    @Override
    public void recordRecall(SessionEvent event, ParseOutcome.Recall recall) {
        if (runtime != null) {
            try {
                runtime.observe(event, recall);
            } catch (RuntimeException ex) {
                LOG.log(System.Logger.Level.WARNING, "词义召回统计写入失败，保留澄清");
            }
        }
    }

    @Override
    public void routedVersion(long version) {
        Diagnostics.version(version);
    }

    @Override
    public void selectionFrom(SessionEvent source) {
        Diagnostics.link(source.operationId());
    }

    @Override
    public void recordSelection(SessionEvent user, SessionEvent answer, Turn.Choice choice) {
        if (runtime != null) {
            try {
                runtime.selected(user, answer, choice);
            } catch (RuntimeException ex) {
                LOG.log(System.Logger.Level.WARNING, "词义采纳统计写入失败，保留回答");
            }
        }
    }

    private SessionEvent insert(
            String sessionId,
            String type,
            Map<String, Object> payload,
            String body,
            @Nullable String summary,
            int attempt) {
        long seq =
                jdbc.sql("SELECT COALESCE(MAX(seq), 0) + 1 FROM session_event WHERE session_id = ?")
                        .param(sessionId)
                        .query(Long.class)
                        .single();
        var at = clock.instant();
        var listener = OperationContext.current();
        String operationId = listener == null ? null : listener.id();
        try {
            jdbc.sql(
                            "INSERT INTO session_event (session_id, seq, type, payload,"
                                + " created_at,operation_id,operation_terminal,diagnosed_at) VALUES"
                                + " (?, ?, ?, ?, ?,?,?,?)")
                    .params(
                            sessionId,
                            seq,
                            type,
                            body,
                            Timestamp.from(at),
                            operationId,
                            summary,
                            operationId == null ? null : Timestamp.from(java.time.Instant.now()))
                    .update();
        } catch (DuplicateKeyException e) {
            if (attempt >= 5) {
                throw e;
            }
            return insert(sessionId, type, payload, body, summary, attempt + 1);
        }
        return new SessionEvent(sessionId, seq, type, payload, at, operationId);
    }

    @Override
    public List<SessionEvent> after(String sessionId, long afterSeq) {
        return jdbc.sql(
                        "SELECT session_id, seq, type, payload, created_at,operation_id FROM"
                                + " session_event WHERE session_id = ? AND seq > ? ORDER BY seq")
                .params(sessionId, afterSeq)
                .query((rs, n) ->
                        new SessionEvent(
                                rs.getString("session_id"),
                                rs.getLong("seq"),
                                rs.getString("type"),
                                json.readValue(rs.getString("payload"), MAP),
                                rs.getTimestamp("created_at").toInstant(),
                                rs.getString("operation_id")))
                .list();
    }

    @Override
    public boolean hasAnyTypeAfter(String sessionId, long afterSeq, java.util.Set<String> types) {
        if (types.isEmpty()) {
            return false;
        }
        return jdbc.sql(
                        "SELECT 1 FROM session_event WHERE session_id = :sid AND seq > :after"
                                + " AND type IN (:types) FETCH FIRST 1 ROWS ONLY")
                .param("sid", sessionId)
                .param("after", afterSeq)
                .param("types", types)
                .query(Integer.class)
                .optional()
                .isPresent();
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
        return () -> unsubscribe(sessionId, listener);
    }

    private void unsubscribe(String sessionId, Consumer<SessionEvent> listener) {
        listeners.computeIfPresent(
                sessionId,
                (id, feed) -> {
                    feed.clients.remove(listener);
                    return feed.clients.isEmpty() ? null : feed;
                });
    }

    @org.springframework.scheduling.annotation.Scheduled(
            fixedDelayString = "${BI_SESSION_POLL:PT2S}")
    public void poll() {
        listeners.values().forEach(Feed::catchUp);
    }

    private final class Feed {
        private final String sessionId;
        private final List<Consumer<SessionEvent>> clients = new CopyOnWriteArrayList<>();
        private final ReentrantLock feedLock = new ReentrantLock();
        private long cursor;

        private Feed(String sessionId) {
            this.sessionId = sessionId;
            cursor =
                    jdbc.sql("SELECT COALESCE(MAX(seq),0) FROM session_event WHERE session_id=?")
                            .param(sessionId)
                            .query(Long.class)
                            .single();
        }

        private void notifyLocal(SessionEvent e) {
            feedLock.lock();
            try {
                if (e.seq() == cursor + 1) {
                    publish(e);
                } else if (e.seq() > cursor) {
                    catchUpLocked();
                }
            } finally {
                feedLock.unlock();
            }
        }

        private void catchUp() {
            feedLock.lock();
            try {
                catchUpLocked();
            } finally {
                feedLock.unlock();
            }
        }

        private void catchUpLocked() {
            for (var e : after(sessionId, cursor)) {
                publish(e);
            }
        }

        private void publish(SessionEvent event) {
            cursor = event.seq();
            for (var client : clients) {
                try {
                    client.accept(event);
                } catch (RuntimeException ex) {
                    // 事件已持久化，单个订阅者失败不能中断问数或让其他连接漏掉这个序号。
                    unsubscribe(sessionId, client);
                    LOG.log(
                            System.Logger.Level.WARNING,
                            "已移除异常会话订阅，事件序号 {0}，异常类型 {1}",
                            event.seq(),
                            ex.getClass().getSimpleName());
                }
            }
        }
    }

    @Override
    public void deleteSession(String sessionId) {
        jdbc.sql("DELETE FROM session_event WHERE session_id = ?").param(sessionId).update();
        listeners.remove(sessionId);
    }
}
