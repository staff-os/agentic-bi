package io.staffos.app.intelligence;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.app.intelligence.GoalProgressService.ProgressRequest;
import io.staffos.app.intelligence.GoalProgressService.ProgressResult;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 保存可重新授权的请求。回答事件与看板不持久化计划名称、组织或金额。 */
@Service
public class GoalReferences {
    public record GoalLink(String goalRef) {}

    public record GoalView(String metricName, String orgId, String month, ProgressResult result) {}

    private final GoalDirectory directory;
    private final GoalProgressService progress;
    private final SemanticRepository semantics;
    private final JdbcClient db;
    private final JsonMapper json;
    private final Clock clock;
    private final boolean enabled;

    public GoalReferences(
            GoalDirectory directory,
            GoalProgressService progress,
            SemanticRepository semantics,
            JdbcClient db,
            JsonMapper json,
            Clock clock,
            @Value("${bi.goals.enabled:false}") boolean goals,
            @Value("${bi.goals.progress-enabled:false}") boolean active) {
        this.directory = directory;
        this.progress = progress;
        this.semantics = semantics;
        this.db = db;
        this.json = json;
        this.clock = clock;
        this.enabled = goals && active;
    }

    public boolean answer(
            String session,
            String message,
            Scope who,
            List<String> datasets,
            SessionEventStore events) {
        if (!enabled || !GoalQuestion.matches(message)) {
            return false;
        }
        var model = semantics.current(who);
        var candidates =
                directory.visible(who).stream()
                        .filter(p ->
                                datasets.isEmpty()
                                        || datasets.containsAll(model.datasetsOf(p.metricKey())))
                        .toList();
        if (candidates.isEmpty() && !message.contains("目标") && !message.contains("预算")) {
            return false;
        }
        var request = GoalQuestion.select(message, LocalDate.now(clock), candidates);
        if (request == null) {
            events.append(
                    session,
                    EventType.CLARIFICATION,
                    Map.of(
                            "question",
                            "请明确月份、组织、已发布的指标和目标版本。复杂分析请分开提问，当前范围需有可查看的月度计划。",
                            "kind",
                            "append",
                            "text",
                            message,
                            "original",
                            message,
                            "options",
                            List.of()));
        } else {
            var link = create(who, request);
            events.append(
                    session,
                    EventType.GOAL_PROGRESS,
                    Map.of("goalRef", link.goalRef(), "text", "按当前权限重新读取经营目标进度"));
        }
        events.append(session, EventType.TURN_DONE, Map.of());
        return true;
    }

    public void requireEnabled() {
        if (!enabled) {
            throw GoalCatalog.hidden();
        }
    }

    public GoalLink create(Scope who, ProgressRequest request) {
        validate(who, request);
        String id = Ids.newId("gpr");
        db.sql("INSERT INTO goal_reference(tenant,ref_id,plan_id,request_body) VALUES(?,?,?,?)")
                .params(who.tenant(), id, request.planId(), json.writeValueAsString(request))
                .update();
        return new GoalLink(id);
    }

    private void validate(Scope who, ProgressRequest request) {
        if (!enabled) {
            throw GoalCatalog.hidden();
        }
        progress.validate(who, request);
    }

    private ProgressRequest request(Scope who, String id) {
        if (!enabled) {
            throw GoalCatalog.hidden();
        }
        var body =
                db.sql("SELECT request_body FROM goal_reference WHERE tenant=? AND ref_id=?")
                        .params(who.tenant(), id)
                        .query(String.class)
                        .optional()
                        .orElseThrow(GoalCatalog::hidden);
        return json.readValue(body, ProgressRequest.class);
    }

    public void check(Scope who, String id) {
        validate(who, request(who, id));
    }

    public GoalView view(Scope who, String id) {
        var r = request(who, id);
        var result = progress.evaluate(who, r);
        var plan =
                directory.visible(who).stream()
                        .filter(p ->
                                p.planId().equals(r.planId()) && p.orgIds().contains(r.orgId()))
                        .findFirst()
                        .orElseThrow(GoalCatalog::hidden);
        return new GoalView(plan.metricName(), r.orgId(), plan.month(), result);
    }
}
