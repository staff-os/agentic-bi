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
import io.staffos.common.Scope;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.result.Lineage;
import io.staffos.review.AnalysisReport;
import io.staffos.review.ReviewAgent;
import io.staffos.review.ReviewResult;
import io.staffos.semantic.service.SemanticRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 执行会话计划，按计划编号记录进度，并协调停止与报告发布。 */
final class PlanRunner {
  private final SemanticRepository semantics;
  private final PlanExecutor executor;
  private final ReviewAgent reviewer;
  private final SessionEventStore events;
  private final SessionStore sessions;

  PlanRunner(
      SemanticRepository semantics,
      PlanExecutor executor,
      ReviewAgent reviewer,
      SessionEventStore events,
      SessionStore sessions) {
    this.semantics = semantics;
    this.executor = executor;
    this.reviewer = reviewer;
    this.events = events;
    this.sessions = sessions;
  }

  /** 运行时数据仅在本实例内使用。 */
  record PlanState(
      String sessionId,
      Scope scope,
      TaskGraph graph,
      Map<String, ToolOutput> outputs,
      @Nullable FilterNode filters,
      List<String> datasets,
      boolean awaitingConfirmation) {}

  void run(PlanState st, boolean controlled) {
    String planId = st.graph().id();
    String sid = st.sessionId();
    AnalysisReport report;
    ReviewResult review;
    try {
      if (!st.datasets().isEmpty()) {
        var model = semantics.current();
        for (var node : st.graph().nodes()) {
          if (node.params().get("metric") instanceof String metric
              && (model.metric(metric).isEmpty()
                  || !st.datasets().containsAll(model.datasetsOf(metric)))) {
            throw new BiException(ErrorCode.INVALID_QUERY, "指标已不属于限定数据，请重新提问");
          }
        }
      }
      executor.run(
          st.graph(),
          st.outputs(),
          st.scope(),
          st.filters(),
          listener(sid, planId, st.scope()),
          () -> controlled && sessions.runState(planId) != RunState.RUNNING);
      report = report(st.outputs());
      review = report == null ? null : reviewer.review(report);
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
    if (report != null && review != null) {
      Map<String, Object> reportPayload = new LinkedHashMap<>();
      reportPayload.put("planId", planId);
      reportPayload.put("report", report);
      reportPayload.put("accessVersion", st.scope().permissionFingerprint());
      reportPayload.put("modelVersion", semantics.current().version());
      List<Map<String, Object>> steps = stepLineages(st.graph(), st.outputs(), st.scope());
      if (!steps.isEmpty()) {
        reportPayload.put("stepLineages", steps);
      }
      events.append(sid, EventType.REPORT, reportPayload);
      events.append(sid, EventType.REVIEW, Map.of("planId", planId, "review", review));
    } else {
      String why =
          st.graph().nodes().stream()
              .filter(n -> n.status() == NodeStatus.DONE && n.summary() != null)
              .map(TaskNode::summary)
              .reduce((a, b) -> b)
              .orElse("计划没有完成");
      events.append(sid, EventType.ANSWER, Map.of("text", why, "planId", planId));
    }
    events.append(sid, EventType.TURN_DONE, Map.of("planId", planId));
  }

  /** 停止请求和报告发布争用同一状态，避免已接受停止又发出报告。 */
  private boolean finishOrStop(PlanState st) {
    String id = st.graph().id();
    if (sessions.transition(id, RunState.RUNNING, RunState.FINISHED)) {
      return true;
    }
    if (sessions.transition(id, RunState.STOPPING, RunState.STOPPED)) {
      abandon(st, "用户已停止分析");
      events.append(st.sessionId(), EventType.TURN_DONE, Map.of("planId", id, "stopped", true));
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
        payload.put("tool", node.tool());
        payload.put("summary", output.summary());
        if (output.evidence() != null) {
          payload.put("evidence", output.evidence());
        }
        if (output.data().get("lineage") instanceof Lineage lin) {
          payload.put("lineage", canSeeSql ? lin : lin.withoutSqlParams());
          if (canSeeSql && output.data().get("sql") instanceof String sql && !sql.isBlank()) {
            payload.put("sql", sql);
          }
          if (output.data().get("freshness") instanceof List<?> fresh && !fresh.isEmpty()) {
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
            sid, EventType.NODE_ABANDONED, Map.of("planId", planId, "nodes", nodeIds, "why", why));
      }
    };
  }
}
