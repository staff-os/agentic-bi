package io.staffos.agent;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Sessions in memory. */
public final class InMemorySessionStore implements SessionStore {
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
        .sorted(Comparator.comparing(Session::pinned).thenComparing(Session::createdAt).reversed())
        .toList();
  }

  @Override
  public void update(Session session) {
    sessions.put(session.id(), session);
  }

  @Override
  public void delete(String id) {
    sessions.remove(id);
  }
}
