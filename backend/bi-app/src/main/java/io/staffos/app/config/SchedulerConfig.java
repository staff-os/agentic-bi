package io.staffos.app.config;

import io.staffos.agent.AgentService;
import io.staffos.agent.ReportPeriod;
import io.staffos.agent.SkillRun;
import io.staffos.app.store.ReportRecipients;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.common.ScopeResolver;
import io.staffos.freshness.FreshnessService;
import io.staffos.governance.security.LocalAccount;
import io.staffos.governance.security.LocalAccountStore;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.review.AnalysisReport;
import io.staffos.review.Claim;
import io.staffos.review.ReviewResult;
import io.staffos.scheduler.DeliveryChannel;
import io.staffos.scheduler.ReportOutcome;
import io.staffos.scheduler.ReportSchedule;
import io.staffos.scheduler.ReportScheduler;
import io.staffos.scheduler.ReportSkipped;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.util.List;
import javax.sql.DataSource;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/** Scheduled reports run through the agent and are delivered only after review passes. */
@Configuration
public class SchedulerConfig {
    private static final Logger LOG = LoggerFactory.getLogger(SchedulerConfig.class);

    @Bean
    ReportScheduler reportScheduler(
            Clock clock,
            AgentService agent,
            DeliveryChannel channel,
            ScopeResolver grants,
            ReportScheduler.Store store,
            LocalAccountStore accounts,
            ReportRecipients recipients,
            PermissionEngine permissions,
            SemanticRepository semantics) {
        return new ReportScheduler(
                clock,
                (schedule, member) -> {
                    Scope identity =
                            member == null
                                    ? schedule.owner()
                                    : recipients.identity(schedule, member);
                    Scope scope = grants.resolve(current(accounts, identity));
                    if (member != null) {
                        requireMetrics(agent, schedule, scope);
                    }
                    // read before computing: a change made meanwhile makes the report outdated, not
                    // current
                    String access = permissions.fingerprint(semantics.current(scope), scope);
                    try {
                        return report(agent, schedule, scope, access);
                    } catch (RuntimeException e) {
                        LOG.warn("Report {} failed for one identity", schedule.id(), e);
                        throw e;
                    }
                },
                channel,
                store);
    }

    /** Reports wait for the datasets behind their metrics, up to the end of the reported period. */
    @Bean
    SmartInitializingSingleton reportLateness(
            ReportScheduler scheduler,
            FreshnessService freshness,
            SemanticRepository semantics,
            QueryService queries) {
        MetricReadiness readiness = new MetricReadiness(freshness, semantics);
        return () -> {
            scheduler.waitForQuality(s -> waiting(s, queries));
            scheduler.useLateness(s -> {
                if (!(s.variables().get("metrics") instanceof List<?> metrics)) {
                    return null;
                }
                String range = ReportPeriod.of(s.variables()).range();
                var check =
                        readiness.check(
                                s.owner().tenant(),
                                metrics.stream().map(String::valueOf).toList(),
                                queries.period(TimeRange.relative(range, null)).end());
                return check.ready() ? null : check.reason();
            });
        };
    }

    /** 等待窗口沿用时效设置。只试编译并读取检查摘要，实际生成时按每个接收人的权限再次检查。 */
    private static boolean waiting(ReportSchedule schedule, QueryService queries) {
        if (!(schedule.variables().get("metrics") instanceof List<?> metrics)) {
            return false;
        }
        try {
            var period = ReportPeriod.of(schedule.variables());
            var time =
                    new TimeSpec(
                            null,
                            null,
                            TimeRange.relative(period.range(), null),
                            List.of(period.compare()),
                            null,
                            null);
            for (Object key : metrics) {
                var q =
                        new SemanticQuery(
                                SemanticQuery.VERSION,
                                null,
                                List.of(SemanticQuery.MetricRef.of(String.valueOf(key))),
                                List.of(),
                                List.of(),
                                null,
                                null,
                                time,
                                List.of(),
                                null,
                                null);
                var status = queries.qualityFor(q, schedule.owner());
                if (status != null && status.held()) {
                    return true;
                }
            }
        } catch (RuntimeException unavailable) {
            // 不能判断时交给实际接收人的受权查询处理。
            return false;
        }
        return false;
    }

    /** The metrics were chosen by the creator, who may see more than this recipient. */
    private static void requireMetrics(AgentService agent, ReportSchedule schedule, Scope scope) {
        try {
            agent.reportVariables(schedule.variables(), scope);
        } catch (BiException e) {
            if (e.code() == ErrorCode.INVALID_QUERY || e.code() == ErrorCode.PERMISSION_DENIED) {
                throw new ReportSkipped("无权查看报告所选的指标或维度，或它们已下线");
            }
            throw e;
        }
    }

    private static ReportOutcome report(
            AgentService agent, ReportSchedule schedule, Scope scope, String access) {
        SkillRun run = agent.runSkill(schedule.skill(), schedule.variables(), scope);
        AnalysisReport report = run.report();
        ReviewResult review = run.review();
        if (report == null || review == null) {
            return new ReportOutcome(false, schedule.name(), "", "LOW", List.of("报告没有生成"), access);
        }
        StringBuilder body = new StringBuilder();
        var checkStatus = run.quality();
        if (checkStatus != null && checkStatus.needsAttention() && !checkStatus.held()) {
            body.append("数据质量：").append(checkStatus.note()).append("\n");
        }
        body.append(report.conclusion());
        for (Claim c : report.claims()) {
            body.append("\n- ").append(c.text());
        }
        return new ReportOutcome(
                review.passed(),
                report.title(),
                body.toString(),
                review.credibility().name(),
                review.issues().stream().map(ReviewResult.Issue::problem).toList(),
                access);
    }

    /** A user as their built-in account is now: a disabled one runs nothing, roles may differ. */
    private static Scope current(LocalAccountStore accounts, Scope user) {
        LocalAccount account = accounts.findByUsername(user.tenant(), user.userId()).orElse(null);
        if (account == null) {
            return user;
        }
        if (!account.enabled()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "创建人的账号已停用");
        }
        return account.scope();
    }

    @Bean
    LockProvider lockProvider(DataSource dataSource) {
        return new JdbcTemplateLockProvider(
                JdbcTemplateLockProvider.Configuration.builder()
                        .withJdbcTemplate(new JdbcTemplate(dataSource))
                        .usingDbTime()
                        .build());
    }
}
