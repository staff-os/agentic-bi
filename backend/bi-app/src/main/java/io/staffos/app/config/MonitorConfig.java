package io.staffos.app.config;

import io.staffos.agent.AgentService;
import io.staffos.agent.SkillRun;
import io.staffos.agent.plan.NodeStatus;
import io.staffos.agent.plan.TaskNode;
import io.staffos.common.Scope;
import io.staffos.common.ScopeResolver;
import io.staffos.common.directory.UserDirectory;
import io.staffos.dashboard.DashboardCodec;
import io.staffos.dashboard.DashboardService;
import io.staffos.monitor.AlertAnalyst.Request;
import io.staffos.monitor.AlertAnalyst.Result;
import io.staffos.monitor.AlertAnalyst.State;
import io.staffos.monitor.AlertIncidents;
import io.staffos.monitor.AnalysisLog;
import io.staffos.monitor.InboxService;
import io.staffos.monitor.InboxStore;
import io.staffos.monitor.IncidentStore;
import io.staffos.monitor.MailOutbox;
import io.staffos.monitor.MonitorCodec;
import io.staffos.monitor.MonitorService;
import io.staffos.monitor.MonitorStore;
import io.staffos.query.QueryService;
import io.staffos.review.AnalysisReport;
import io.staffos.review.ReviewResult;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.ZoneId;
import java.util.Objects;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Subscriptions, alerts and the inbox. Every scheduled run computes each recipient's numbers with
 * that recipient's own permissions, as recorded in the user directory.
 */
@Configuration(proxyBeanMethods = false)
public class MonitorConfig {

    @Bean
    MonitorCodec monitorCodec(DashboardCodec dashboards) {
        return new MonitorCodec(dashboards);
    }

    @Bean
    ResolvedUserDirectory.Holder resolvedUserDirectory(
            UserDirectory directory, ScopeResolver grants) {
        return new ResolvedUserDirectory.Holder(new ResolvedUserDirectory(directory, grants));
    }

    @Bean
    MonitorService monitorService(
            MonitorStore store,
            InboxStore inbox,
            ResolvedUserDirectory.Holder directory,
            MailOutbox mail,
            DashboardService dashboards,
            QueryService queries,
            SemanticRepository semantics,
            Clock clock,
            ZoneId zone) {
        return new MonitorService(
                store,
                inbox,
                directory.directory(),
                mail,
                dashboards,
                queries,
                semantics,
                clock,
                zone);
    }

    @Bean
    AlertIncidents alertIncidents(IncidentStore store, MonitorStore items, Clock clock) {
        return new AlertIncidents(store, items, clock);
    }

    @Bean
    SmartInitializingSingleton alertFollowUp(MonitorService monitors, AlertIncidents incidents) {
        return () -> monitors.useIncidents(incidents);
    }

    /** Alerts may explain what they found, unless the deployment turns it off. */
    @Bean
    SmartInitializingSingleton alertAnalyst(
            MonitorService monitors,
            AgentService agent,
            AnalysisLog analyses,
            @Value("${bi.alerts.analyses-per-day:5}") int perDay) {
        return () -> {
            if (perDay > 0) {
                monitors.useAnalyst(
                        (request, scope) -> analyze(agent, request, scope), analyses, perDay);
            }
        };
    }

    /** 归因在会话外运行，只有审查通过的结论才交给告警。 */
    private static Result analyze(AgentService agent, Request r, Scope scope) {
        SkillRun run = agent.attribute(r.metric(), r.range(), r.compare(), r.where(), scope);
        AnalysisReport report = run.report();
        ReviewResult review = run.review();
        if (report != null && review != null) {
            return new Result(
                    review.passed() ? State.CONCLUDED : State.REJECTED, report.conclusion());
        }
        if (run.nodes().stream().anyMatch(n -> n.status() == NodeStatus.FAILED)) {
            return new Result(State.FAILED, null);
        }
        return new Result(
                State.FLAT,
                run.nodes().stream()
                        .filter(n -> n.status() == NodeStatus.DONE)
                        .map(TaskNode::summary)
                        .filter(Objects::nonNull)
                        .findFirst()
                        .orElse(null));
    }

    @Bean
    InboxService inboxService(InboxStore inbox, Clock clock) {
        return new InboxService(inbox, clock);
    }
}
