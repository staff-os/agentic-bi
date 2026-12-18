package io.staffos.app.web;

import io.staffos.agent.AgentService;
import io.staffos.agent.PlanEdits;
import io.staffos.agent.plan.TaskGraph;
import io.staffos.agent.plan.TaskNode;
import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Human-in-the-loop plan control: view, edit and confirm, re-run a node. */
@RestController
@RequestMapping("/api/v1/plans")
public class PlanController {
  private final AgentService agent;
  private final ExecutorService executor;

  public PlanController(AgentService agent, ExecutorService agentExecutor) {
    this.agent = agent;
    this.executor = agentExecutor;
  }

  /**
   * A plan.
   *
   * @param id plan id
   * @param skill scenario skill
   * @param nodes nodes and their states
   */
  public record PlanView(String id, String skill, List<TaskNode> nodes) {}

  @GetMapping("/{id}")
  public PlanView plan(@PathVariable String id) {
    TaskGraph g = agent.plan(id, CurrentScope.get());
    return new PlanView(g.id(), g.skill(), g.nodes());
  }

  @Audited("plan.confirm")
  @PostMapping("/{id}/confirm")
  public ResponseEntity<Map<String, Object>> confirm(
      @PathVariable String id, @RequestBody(required = false) PlanEdits edits) {
    Scope scope = CurrentScope.get();
    agent.plan(id, scope);
    PlanEdits e = edits == null ? PlanEdits.NONE : edits;
    executor.submit(() -> agent.confirm(id, e, scope));
    return ResponseEntity.accepted().body(Map.of("accepted", true));
  }

  @Audited("plan.edit")
  @PostMapping("/{id}/nodes/{nodeId}")
  public ResponseEntity<Map<String, Object>> edit(
      @PathVariable String id,
      @PathVariable String nodeId,
      @RequestBody Map<String, Object> params) {
    Scope scope = CurrentScope.get();
    agent.plan(id, scope).node(nodeId);
    executor.submit(() -> agent.edit(id, nodeId, params, scope));
    return ResponseEntity.accepted().body(Map.of("accepted", true));
  }
}
