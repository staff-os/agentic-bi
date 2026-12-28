package io.staffos.app.web;

import io.staffos.agent.AgentService;
import io.staffos.agent.PlanEdits;
import io.staffos.agent.plan.TaskGraph;
import io.staffos.agent.plan.TaskNode;
import io.staffos.app.diagnostics.Diagnostics;
import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import org.jspecify.annotations.Nullable;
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
    private final Diagnostics diagnostics;
    private final ExecutorService executor;

    public PlanController(
            AgentService agent, ExecutorService agentExecutor, Diagnostics diagnostics) {
        this.agent = agent;
        this.diagnostics = diagnostics;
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

    @Audited("plan.stop")
    @PostMapping("/{id}/stop")
    public ResponseEntity<Void> stop(@PathVariable String id) {
        agent.stop(id, CurrentScope.get());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/options")
    public AgentService.PlanOptions planOptions(@PathVariable String id) {
        return agent.planOptions(id, CurrentScope.get());
    }

    public record Reanalysis(@Nullable @Size(max = 5) List<@NotBlank String> dimensions) {}

    @Audited("plan.reanalyze")
    @PostMapping("/{id}/reanalyze")
    public ResponseEntity<Map<String, String>> reanalyze(
            @PathVariable String id, @Valid @RequestBody Reanalysis request) {
        String next = agent.reanalyze(id, request.dimensions(), CurrentScope.get(), executor);
        return ResponseEntity.accepted()
                .body(Map.of("operationId", Diagnostics.currentId(), "planId", next));
    }

    @Audited("plan.confirm")
    @PostMapping("/{id}/confirm")
    public ResponseEntity<Map<String, Object>> confirm(
            @PathVariable String id, @RequestBody(required = false) PlanEdits edits) {
        Scope scope = CurrentScope.get();
        agent.confirm(id, edits == null ? PlanEdits.NONE : edits, scope, executor);
        return ResponseEntity.accepted()
                .body(Map.of("operationId", Diagnostics.currentId(), "accepted", true));
    }

    @Audited("plan.edit")
    @PostMapping("/{id}/nodes/{nodeId}")
    public ResponseEntity<Map<String, Object>> edit(
            @PathVariable String id,
            @PathVariable String nodeId,
            @RequestBody Map<String, Object> params) {
        Scope scope = CurrentScope.get();
        agent.plan(id, scope).node(nodeId);
        executor.submit(
                io.staffos.common.OperationContext.wrap(() -> {
                    try {
                        agent.edit(id, nodeId, params, scope);
                    } catch (RuntimeException e) {
                        diagnostics.failure();
                        org.slf4j.LoggerFactory.getLogger(PlanController.class)
                                .error("计划编辑失败，诊断编号 {}", Diagnostics.currentId());
                    }
                }));
        return ResponseEntity.accepted()
                .body(Map.of("operationId", Diagnostics.currentId(), "accepted", true));
    }
}
