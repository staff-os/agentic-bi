package io.aibi.app.config;

import io.aibi.agent.AgentService;
import io.aibi.agent.SkillRun;
import io.aibi.common.ScopeResolver;
import io.aibi.review.AnalysisReport;
import io.aibi.review.Claim;
import io.aibi.review.ReviewResult;
import io.aibi.scheduler.DeliveryChannel;
import io.aibi.scheduler.ReportOutcome;
import io.aibi.scheduler.ReportScheduler;
import java.time.Clock;
import java.util.List;
import javax.sql.DataSource;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/** Scheduled reports run through the agent and are delivered only after review passes. */
@Configuration
public class SchedulerConfig {

  @Bean
  ReportScheduler reportScheduler(
      Clock clock, AgentService agent, DeliveryChannel channel, ScopeResolver grants) {
    return new ReportScheduler(
        clock,
        schedule -> {
          SkillRun run =
              agent.runSkill(
                  schedule.skill(), schedule.variables(), grants.resolve(schedule.owner()));
          AnalysisReport report = run.report();
          ReviewResult review = run.review();
          if (report == null || review == null) {
            return new ReportOutcome(false, schedule.name(), "", "LOW", List.of("报告没有生成"));
          }
          StringBuilder body = new StringBuilder(report.conclusion());
          for (Claim c : report.claims()) {
            body.append("\n- ").append(c.text());
          }
          return new ReportOutcome(
              review.passed(),
              report.title(),
              body.toString(),
              review.credibility().name(),
              review.issues().stream().map(ReviewResult.Issue::problem).toList());
        },
        channel);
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
