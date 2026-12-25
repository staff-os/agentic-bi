package io.staffos.agent.event;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Event log kept in memory; the app module persists events through a JDBC implementation. */
public final class InMemorySessionEventStore implements SessionEventStore {
    private final Clock clock;
    private final Map<String, List<SessionEvent>> events = new ConcurrentHashMap<>();
    private final Map<String, List<Consumer<SessionEvent>>> listeners = new ConcurrentHashMap<>();

    public InMemorySessionEventStore(Clock clock) {
        this.clock = clock;
    }

    @Override
    public SessionEvent append(String sessionId, String type, Map<String, Object> payload) {
        SessionEvent e;
        List<SessionEvent> log = events.computeIfAbsent(sessionId, k -> new ArrayList<>());
        synchronized (log) {
            e = new SessionEvent(sessionId, log.size() + 1L, type, payload, clock.instant());
            log.add(e);
        }
        for (Consumer<SessionEvent> l : listeners.getOrDefault(sessionId, List.of())) {
            l.accept(e);
        }
        return e;
    }

    @Override
    public List<SessionEvent> after(String sessionId, long afterSeq) {
        List<SessionEvent> log = events.getOrDefault(sessionId, List.of());
        synchronized (log) {
            return log.stream().filter(e -> e.seq() > afterSeq).toList();
        }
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
        events.remove(sessionId);
    }
}
