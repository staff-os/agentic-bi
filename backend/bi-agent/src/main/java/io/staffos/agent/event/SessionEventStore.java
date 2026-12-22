package io.staffos.agent.event;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/** Append-only event log per session, with live subscriptions. */
public interface SessionEventStore {

  /** Appends an event and notifies subscribers; returns it with its sequence number. */
  SessionEvent append(String sessionId, String type, Map<String, Object> payload);

  /** Events with {@code seq > afterSeq}, in order. */
  List<SessionEvent> after(String sessionId, long afterSeq);

  /** One event, when it still exists. */
  default Optional<SessionEvent> find(String sessionId, long seq) {
    return after(sessionId, seq - 1).stream().filter(e -> e.seq() == seq).findFirst();
  }

  /** Subscribes to new events of a session; close the handle to stop. */
  AutoCloseable subscribe(String sessionId, Consumer<SessionEvent> listener);

  /** Removes every event of a deleted session. */
  void deleteSession(String sessionId);
}
