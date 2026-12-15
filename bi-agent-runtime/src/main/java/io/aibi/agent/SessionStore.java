package io.aibi.agent;

import java.util.List;
import java.util.Optional;

/** Session persistence. */
public interface SessionStore {
  void save(Session session);

  Optional<Session> find(String id);

  List<Session> byOwner(String tenant, String owner);
}
