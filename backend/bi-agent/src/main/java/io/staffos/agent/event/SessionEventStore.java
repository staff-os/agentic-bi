package io.staffos.agent.event;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.Turn;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Append-only event log per session, with live subscriptions. */
public interface SessionEventStore {

    /** Appends an event and notifies subscribers; returns it with its sequence number. */
    SessionEvent append(String sessionId, String type, Map<String, Object> payload);

    /** 仅对真实的会话澄清与选择后回答登记效果。 */
    default void recordRecall(SessionEvent event, ParseOutcome.Recall recall) {}

    /** 只有通过既有回放检查的选项才登记来源。 */
    default void selectionFrom(SessionEvent source) {}

    /** 当前轮次路由所用语义版本，不额外读取模型。 */
    default void routedVersion(long version) {}

    default void recordSelection(SessionEvent user, SessionEvent answer, Turn.Choice choice) {}

    /** Events with {@code seq > afterSeq}, in order. */
    List<SessionEvent> after(String sessionId, long afterSeq);

    /** 判断指定序号之后是否存在任意给定类型的事件，避免不必要的正文反序列化。 */
    default boolean hasAnyTypeAfter(String sessionId, long afterSeq, Set<String> types) {
        return after(sessionId, afterSeq).stream().anyMatch(e -> types.contains(e.type()));
    }

    /** Subscribes to new events of a session; close the handle to stop. */
    AutoCloseable subscribe(String sessionId, Consumer<SessionEvent> listener);

    /** Removes every event of a deleted session. */
    void deleteSession(String sessionId);
}
