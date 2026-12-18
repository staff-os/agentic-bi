package io.staffos.agent;

import java.util.List;
import java.util.Optional;

/** Session persistence. */
public interface SessionStore {
  void save(Session session);

  Optional<Session> find(String id);

  /** The owner's sessions, pinned ones first, then newest first. */
  List<Session> byOwner(String tenant, String owner);

  /** Changes the title or pin of a saved session. */
  void update(Session session);

  /** Removes a session. */
  void delete(String id);
}
