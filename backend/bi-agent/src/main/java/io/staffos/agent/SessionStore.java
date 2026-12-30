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

    /** 服务端检查会话归属，任何问数路径都须在同一租户下操作本人的会话。 */
    default Session owned(String id, io.staffos.common.Scope scope) {
        var session =
                find(id).orElseThrow(() ->
                        new io.staffos.common.BiException(
                                io.staffos.common.ErrorCode.NOT_FOUND, "No session " + id));
        if (!session.owner().equals(scope.userId()) || !session.tenant().equals(scope.tenant())) {
            throw new io.staffos.common.BiException(
                    io.staffos.common.ErrorCode.PERMISSION_DENIED,
                    "Session " + id + " belongs to another user");
        }
        return session;
    }

    default Session edit(
            String id,
            io.staffos.common.Scope scope,
            @org.jspecify.annotations.Nullable String title,
            @org.jspecify.annotations.Nullable Boolean pinned) {
        var item = owned(id, scope);
        if (title != null) {
            if (title.isBlank()) {
                throw new io.staffos.common.BiException(
                        io.staffos.common.ErrorCode.INVALID_QUERY, "会话标题不能为空");
            }
            item = item.withTitle(title.strip());
        }
        if (pinned != null) {
            item = item.withPinned(pinned);
        }
        update(item);
        return item;
    }

    /** The owner's sessions, pinned ones first, then newest first. */
    List<Session> byOwner(String tenant, String owner);

    /** Changes the title or pin of a saved session. */
    void update(Session session);

    /** Removes a session. */
    void delete(String id);
}
