package io.staffos.agent;

import io.staffos.agent.SessionStore.RunState;
import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.plan.NodeStatus;
import io.staffos.agent.plan.PlanExecutor;
import io.staffos.agent.plan.PlanListener;
import io.staffos.agent.plan.TaskGraph;
import io.staffos.agent.plan.TaskNode;
import io.staffos.agent.tool.ToolOutput;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.OperationContext;
import io.staffos.common.OperationContext.Outcome;
import io.staffos.common.OperationContext.Stage;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.result.Lineage;
import io.staffos.query.result.QueryQuality;
import io.staffos.review.AnalysisReport;
import io.staffos.review.Claim;
import io.staffos.review.Period;
import io.staffos.review.ReviewResult;
import io.staffos.semantic.service.SemanticRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/** 执行会话计划，按计划编号记录进度，并协调停止与报告发布。 */
final class PlanRunner {
    private final SemanticRepository semantics;
    private final QueryService queries;
    private final PlanExecutor executor;
    private final Reviews reviews;
    private final SessionEventStore events;
    private final SessionStore sessions;

    PlanRunner(
            SemanticRepository semantics,
            QueryService queries,
            PlanExecutor executor,
            Reviews reviews,
            SessionEventStore events,
            SessionStore sessions) {
        this.semantics = semantics;
        this.queries = queries;
        this.executor = executor;
        this.reviews = reviews;
        this.events = events;
        this.sessions = sessions;
    }

    /**
     * 运行时数据仅在本实例内使用。
     *
     * @param asked 问题要求的时间范围，审查时与证据实际覆盖的日期核对；没说时间或用户改过日期时为空
     */
    record PlanState(
            String sessionId,
            Scope scope,
            TaskGraph graph,
            Map<String, ToolOutput> outputs,
            @Nullable FilterNode filters,
            List<String> datasets,
            boolean awaitingConfirmation,
            @Nullable TimeRange asked) {

        /** 待确认的计划，使用当前用户的权限。 */
        static PlanState of(String planId, SessionStore.Proposal p, Scope scope) {
            return new PlanState(
                    p.sessionId(),
                    scope,
                    new TaskGraph(planId, p.skill(), p.nodes()),
                    new ConcurrentHashMap<>(),
                    p.filters(),
                    p.datasets(),
                    true,
                    p.asked());
        }

        PlanState confirmed(TaskGraph edited) {
            return new PlanState(
                    sessionId, scope, edited, outputs, filters, datasets, false, asked);
        }

        PlanState askedFor(@Nullable TimeRange range) {
            return new PlanState(
                    sessionId,
                    scope,
                    graph,
                    outputs,
                    filters,
                    datasets,
                    awaitingConfirmation,
                    range);
        }
    }

    SkillRun reviewSkill(
            TaskGraph graph,
            Map<String, ToolOutput> outputs,
            Scope scope,
            String skillName,
            Map<String, Object> variables) {
        var checks = ToolOutput.checks(outputs);
        var quality = queries.recheck(scope, checks);
        AnalysisReport report = PlanRunner.allowed(PlanRunner.report(outputs), quality);
        ReviewResult review =
                reviews.review(
                        Reviews.Entry.REPORT, report, outputs, null, period(skillName, variables));
        if (quality == null || !quality.held()) {
            quality = queries.recheck(scope, checks);
        }
        return new SkillRun(
                graph.id(), graph.nodes(), PlanRunner.allowed(report, quality), review, quality);
    }

    /** 周期报告统计的日期，由任务的周期另行折算，不取自计划参数。 */
    private @Nullable Period period(String skillName, Map<String, Object> variables) {
        if (!skillName.equals("weekly-business-report")) {
            return null;
        }
        var p = queries.period(TimeRange.relative(ReportPeriod.of(variables).range(), null));
        return new Period(p.start(), p.end());
    }

    private void validateScope(PlanState st) {
        if (!st.datasets().isEmpty()) {
            var model = semantics.current(st.scope());
            for (var node : st.graph().nodes()) {
                if (node.params().get("metric") instanceof String metric
                        && (model.metric(metric).isEmpty()
                                || !st.datasets().containsAll(model.datasetsOf(metric)))) {
                    throw new BiException(ErrorCode.INVALID_QUERY, "指标已不属于限定数据，请重新提问");
                }
            }
        }
    }

    void run(PlanState st, boolean controlled) {
        String planId = st.graph().id();
        String sid = st.sessionId();
        AnalysisReport report;
        ReviewResult review;
        QueryQuality initial;
        try {
            validateScope(st);
            // 相对时间在执行时折算，隔天确认的计划与取数使用同一天。
            Period asked = asked(st.asked());
            executor.run(
                    st.graph(),
                    st.outputs(),
                    st.scope(),
                    st.filters(),
                    listener(sid, planId, st.scope()),
                    () -> controlled && sessions.runState(planId) != RunState.RUNNING);
            var checks = ToolOutput.checks(st.outputs());
            initial = queries.recheck(st.scope(), checks);
            var candidate = allowed(report(st.outputs()), initial);
            report = candidate;
            review =
                    candidate == null
                            ? null
                            : OperationContext.measure(
                                    Stage.REVIEW,
                                    () ->
                                            reviews.review(
                                                    Reviews.Entry.CHAT,
                                                    candidate,
                                                    st.outputs(),
                                                    st.filters(),
                                                    asked));
        } catch (RuntimeException ex) {
            if (!controlled) {
                throw ex;
            }
            if (finishOrStop(st)) {
                String reason = ex instanceof BiException ? ex.getMessage() : "分析执行失败，请稍后重试";
                abandon(st, reason);
                events.append(sid, EventType.ERROR, Map.of("planId", planId, "message", reason));
                events.append(sid, EventType.TURN_DONE, Map.of("planId", planId, "error", true));
            }
            return;
        }
        if (controlled && !finishOrStop(st)) {
            return;
        }
        var quality =
                initial != null && initial.held()
                        ? initial
                        : queries.recheck(st.scope(), ToolOutput.checks(st.outputs()));
        report = allowed(report, quality);
        recordOutcome(quality, review);
        if (report != null && review != null) {
            Map<String, Object> reportPayload = new LinkedHashMap<>();
            reportPayload.put("planId", planId);
            if (quality != null) {
                reportPayload.put("quality", quality);
            }
            reportPayload.put("report", report);
            reportPayload.put("accessVersion", st.scope().permissionFingerprint());
            reportPayload.put("modelVersion", semantics.current(st.scope()).version());
            List<Map<String, Object>> steps = stepLineages(st.graph(), st.outputs(), st.scope());
            if (!steps.isEmpty()) {
                reportPayload.put("stepLineages", steps);
            }
            events.append(sid, EventType.REPORT, reportPayload);
            events.append(
                    sid,
                    EventType.REVIEW,
                    Map.of(
                            "planId",
                            planId,
                            "review",
                            review,
                            "readAccess",
                            queries.accessFingerprint(st.scope())));
        } else {
            String why =
                    st.graph().nodes().stream()
                            .filter(n -> n.status() == NodeStatus.DONE && n.summary() != null)
                            .map(TaskNode::summary)
                            .reduce((a, b) -> b)
                            .orElse("计划没有完成");
            if (quality != null && quality.needsAttention()) {
                why = quality.held() ? quality.note() : why + "。" + quality.note();
            }
            events.append(sid, EventType.ANSWER, Map.of("text", why, "planId", planId));
        }
        events.append(sid, EventType.TURN_DONE, Map.of("planId", planId));
    }

    /** 最终交付时的质量决定优先于上一步报告的审查。 */
    static void recordOutcome(@Nullable QueryQuality quality, @Nullable ReviewResult review) {
        if (quality != null && quality.held()) {
            OperationContext.outcome(Outcome.QUALITY_HELD);
        } else if (review != null) {
            OperationContext.outcome(review.passed() ? Outcome.REPORT : Outcome.REVIEW_BLOCKED);
        }
    }

    private @Nullable Period asked(@Nullable TimeRange range) {
        if (range == null) {
            return null;
        }
        var p = queries.period(range);
        return new Period(p.start(), p.end());
    }

    /** 停止请求和报告发布争用同一状态，避免已接受停止又发出报告。 */
    private boolean finishOrStop(PlanState st) {
        String id = st.graph().id();
        if (sessions.transition(id, RunState.RUNNING, RunState.FINISHED)) {
            return true;
        }
        if (sessions.transition(id, RunState.STOPPING, RunState.STOPPED)) {
            abandon(st, "用户已停止分析");
            events.append(
                    st.sessionId(), EventType.TURN_DONE, Map.of("planId", id, "stopped", true));
        }
        return false;
    }

    private void abandon(PlanState st, String reason) {
        List<String> ids = st.graph().stop(reason);
        if (!ids.isEmpty()) {
            listener(st.sessionId(), st.graph().id(), st.scope()).abandoned(ids, reason);
        }
    }

    private static List<Map<String, Object>> stepLineages(
            TaskGraph graph, Map<String, ToolOutput> outputs, Scope scope) {
        boolean canSeeSql = scope.hasRole("sql_explorer");
        List<Map<String, Object>> steps = new ArrayList<>();
        for (TaskNode node : graph.nodes()) {
            ToolOutput out = outputs.get(node.id());
            if (out == null || !(out.data().get("lineage") instanceof Lineage lin)) {
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("nodeId", node.id());
            entry.put("title", node.title());
            entry.put("tool", node.tool());
            entry.put("lineage", canSeeSql ? lin : lin.withoutSqlParams());
            if (canSeeSql && out.data().get("sql") instanceof String sql && !sql.isBlank()) {
                entry.put("sql", sql);
            }
            if (out.data().get("freshness") instanceof List<?> fresh && !fresh.isEmpty()) {
                entry.put("freshness", fresh);
            }
            steps.add(entry);
        }
        return steps;
    }

    /** 暂停时只保留已审查的数值事实，去掉推断、事件及行动建议。 */
    static @Nullable AnalysisReport allowed(
            @Nullable AnalysisReport report, @Nullable QueryQuality quality) {
        if (report == null || quality == null || !quality.held()) {
            return report;
        }
        var facts =
                report.claims().stream()
                        .filter(c -> c.kind() == Claim.Kind.FACT && !c.figures().isEmpty())
                        .toList();
        return new AnalysisReport(report.title(), quality.note(), facts, report.evidence());
    }

    static @Nullable AnalysisReport report(Map<String, ToolOutput> outputs) {
        for (ToolOutput o : outputs.values()) {
            if (o.data().get("report") instanceof AnalysisReport r) {
                return r;
            }
        }
        return null;
    }

    private PlanListener listener(String sid, String planId, Scope scope) {
        boolean canSeeSql = scope.hasRole("sql_explorer");
        return new PlanListener() {
            @Override
            public void started(TaskNode node) {
                events.append(
                        sid,
                        EventType.NODE_STARTED,
                        Map.of("planId", planId, "node", node.id(), "title", node.title()));
            }

            @Override
            public void done(TaskNode node, ToolOutput output) {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("planId", planId);
                payload.put("node", node.id());
                payload.put("title", node.title());
                payload.put("readAccess", queries.accessFingerprint(scope));
                payload.put("tool", node.tool());
                var status = output.quality();
                if (status != null) {
                    payload.put("quality", status);
                }
                payload.put("summary", output.progress());
                if (output.evidence() != null) {
                    payload.put("evidence", output.evidence());
                }
                if (output.data().get("lineage") instanceof Lineage lin) {
                    payload.put("lineage", canSeeSql ? lin : lin.withoutSqlParams());
                    if (canSeeSql
                            && output.data().get("sql") instanceof String sql
                            && !sql.isBlank()) {
                        payload.put("sql", sql);
                    }
                    if (output.data().get("freshness") instanceof List<?> fresh
                            && !fresh.isEmpty()) {
                        payload.put("freshness", fresh);
                    }
                }
                events.append(sid, EventType.NODE_DONE, payload);
            }

            @Override
            public void failed(TaskNode node, String error) {
                events.append(
                        sid,
                        EventType.NODE_FAILED,
                        Map.of("planId", planId, "node", node.id(), "error", error));
            }

            @Override
            public void abandoned(List<String> nodeIds, String why) {
                events.append(
                        sid,
                        EventType.NODE_ABANDONED,
                        Map.of("planId", planId, "nodes", nodeIds, "why", why));
            }
        };
    }

    /** 不在会话中执行时没有进度可通知。 */
    static final PlanListener SILENT =
            new PlanListener() {
                @Override
                public void started(TaskNode node) {}

                @Override
                public void done(TaskNode node, ToolOutput output) {}

                @Override
                public void failed(TaskNode node, String error) {}

                @Override
                public void abandoned(List<String> nodeIds, String why) {}
            };
}
