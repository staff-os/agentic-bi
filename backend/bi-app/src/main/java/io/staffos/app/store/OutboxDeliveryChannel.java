package io.staffos.app.store;

import io.staffos.scheduler.DeliveryChannel;
import io.staffos.scheduler.ReportOutcome;
import io.staffos.scheduler.ReportSchedule;
import java.sql.Timestamp;
import java.time.Clock;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Writes reports to the outbox table; a relay sends them by mail or IM. */
@Component
public class OutboxDeliveryChannel implements DeliveryChannel {
  private final JdbcClient jdbc;
  private final Clock clock;

  public OutboxDeliveryChannel(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  @Override
  public void deliver(ReportSchedule schedule, ReportOutcome outcome) {
    jdbc.sql(
            "INSERT INTO report_outbox (schedule_id, title, body, recipients, created_at) VALUES (?, ?, ?, ?, ?)")
        .params(
            schedule.id(),
            outcome.title(),
            outcome.body(),
            String.join(",", schedule.recipients()),
            Timestamp.from(clock.instant()))
        .update();
  }

  /** How many reports a schedule has queued. */
  public int queued(String scheduleId) {
    return jdbc.sql("SELECT COUNT(*) FROM report_outbox WHERE schedule_id = ?")
        .param(scheduleId)
        .query(Integer.class)
        .single();
  }
}
