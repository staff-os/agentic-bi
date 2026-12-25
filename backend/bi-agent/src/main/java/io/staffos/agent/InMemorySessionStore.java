package io.staffos.agent;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Sessions in memory. */
public final class InMemorySessionStore implements SessionStore {
    private final Map<String, Analysis> analyses = new ConcurrentHashMap<>();
    private final Map<String, RunState> states = new ConcurrentHashMap<>();

    @Override
    public void startAnalysis(String id, Analysis analysis) {
        analyses.put(id, analysis);
        states.put(id, RunState.RUNNING);
    }

    @Override
    public Optional<Analysis> analysis(String id) {
        return Optional.ofNullable(analyses.get(id));
    }

    @Override
    public RunState runState(String id) {
        return states.getOrDefault(id, RunState.STOPPED);
    }

    @Override
    public boolean transition(String id, RunState from, RunState to) {
        return states.replace(id, from, to);
    }

    private final Map<String, Proposal> pending = new ConcurrentHashMap<>();
    private final java.util.Set<String> claimed = ConcurrentHashMap.newKeySet();

    @Override
    public void propose(String id, Proposal p) {
        pending.put(id, p);
    }

    @Override
    public Optional<Proposal> proposal(String id) {
        return Optional.ofNullable(pending.get(id));
    }

    @Override
    public boolean claim(String id) {
        return pending.containsKey(id) && claimed.add(id);
    }

    @Override
    public void release(String id) {
        claimed.remove(id);
    }

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    @Override
    public void save(Session session) {
        sessions.put(session.id(), session);
    }

    @Override
    public Optional<Session> find(String id) {
        return Optional.ofNullable(sessions.get(id));
    }

    @Override
    public List<Session> byOwner(String tenant, String owner) {
        return sessions.values().stream()
                .filter(s -> s.tenant().equals(tenant) && s.owner().equals(owner))
                .sorted(
                        Comparator.comparing(Session::pinned)
                                .thenComparing(Session::createdAt)
                                .reversed())
                .toList();
    }

    @Override
    public void update(Session session) {
        sessions.put(session.id(), session);
    }

    @Override
    public void delete(String id) {
        sessions.remove(id);
        analyses.entrySet()
                .removeIf(e -> {
                    if (!e.getValue().sessionId().equals(id)) {
                        return false;
                    }
                    states.remove(e.getKey());
                    return true;
                });
        pending.entrySet().removeIf(e -> e.getValue().sessionId().equals(id));
    }
}
