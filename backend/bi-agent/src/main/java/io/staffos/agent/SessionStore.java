package io.staffos.agent;

import java.util.List;
import java.util.Optional;

/** Session persistence. */
public interface SessionStore {
    void save(Session session);

    /** 仅保存执行参数，不保存创建时的权限。asked 是问题要求的时间范围，旧计划和没说时间的计划为空。 */
    record Proposal(
            String sessionId,
            String skill,
            List<io.staffos.agent.plan.TaskNode> nodes,
            io.staffos.query.protocol.@org.jspecify.annotations.Nullable FilterNode filters,
            List<String> datasets,
            io.staffos.query.protocol.TimeSpec.@org.jspecify.annotations.Nullable TimeRange
                    asked) {}

    /** 仅保存重新规划需要的业务条件，每次取数重新校验当前用户权限。 */
    record Analysis(
            String sessionId,
            String question,
            io.staffos.agent.nlq.QuestionFrame frame,
            List<String> datasets,
            List<String> dimensions) {}

    enum RunState {
        RUNNING,
        STOPPING,
        STOPPED,
        FINISHED
    }

    void startAnalysis(String id, Analysis analysis);

    Optional<Analysis> analysis(String id);

    RunState runState(String id);

    boolean transition(String id, RunState from, RunState to);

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
