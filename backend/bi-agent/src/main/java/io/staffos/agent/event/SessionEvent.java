package io.staffos.agent.event;

import java.time.Instant;
import java.util.Map;

/**
 * One event in a session's log. Sequence numbers increase by one per session, so a client that
 * reconnects asks for events after the last one it saw (SSE {@code Last-Event-ID}).
 *
 * @param sessionId session
 * @param seq sequence number, from 1
 * @param type event type, see {@link EventType}
 * @param payload event data
 * @param at when it happened
 * @param operationId 操作编号，旧记录或后台事件允许缺省
 */
public record SessionEvent(
        String sessionId,
        long seq,
        String type,
        Map<String, Object> payload,
        Instant at,
        @org.jspecify.annotations.Nullable String operationId) {
    public SessionEvent(
            String sessionId, long seq, String type, Map<String, Object> payload, Instant at) {
        this(sessionId, seq, type, payload, at, null);
    }

    public SessionEvent {
        payload = io.staffos.common.Copies.map(payload);
    }
}
