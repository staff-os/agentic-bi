package io.staffos.agent;

import java.util.List;
import java.util.Optional;

/** Session persistence. */
public interface SessionStore {
  void save(Session session);

  /** 仅保存执行参数，不保存创建时的权限。 */
  record Proposal(
      String sessionId,
      String skill,
      List<io.staffos.agent.plan.TaskNode> nodes,
      io.staffos.query.protocol.@org.jspecify.annotations.Nullable FilterNode filters,
      List<String> datasets) {}

  void propose(String id, Proposal proposal);

  Optional<Proposal> proposal(String id);

  boolean claim(String id);

  void release(String id);

  Optional<Session> find(String id);

  /** The owner's sessions, pinned ones first, then newest first. */
  List<Session> byOwner(String tenant, String owner);

  /** Changes the title or pin of a saved session. */
  void update(Session session);

  /** Removes a session. */
  void delete(String id);
}
