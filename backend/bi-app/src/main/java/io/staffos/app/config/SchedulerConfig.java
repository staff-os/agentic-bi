package io.staffos.app.config;

import io.staffos.agent.AgentService;
import io.staffos.agent.SkillRun;
import io.staffos.common.ScopeResolver;
import io.staffos.review.AnalysisReport;
import io.staffos.review.Claim;
import io.staffos.review.ReviewResult;
import io.staffos.scheduler.DeliveryChannel;
import io.staffos.scheduler.ReportOutcome;
import io.staffos.scheduler.ReportScheduler;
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
      Clock clock,
      AgentService agent,
      DeliveryChannel channel,
      ScopeResolver grants,
      ReportScheduler.Store store) {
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
          for (String n : report.notes()) {
            body.append("\n注意：").append(n);
          }
          return new ReportOutcome(
              review.passed(),
              report.title(),
              body.toString(),
              review.credibility().name(),
              review.issues().stream().map(ReviewResult.Issue::problem).toList());
        },
        channel,
        store);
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
