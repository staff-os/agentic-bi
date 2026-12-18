package io.staffos.app.store;

import io.staffos.monitor.MailOutbox;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Subscription and alert e-mails go to the same outbox table as scheduled reports. */
@Component
public class OutboxMail implements MailOutbox {
  private final JdbcClient jdbc;
  private final Clock clock;

  public OutboxMail(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  @Override
  public void send(String itemId, String subject, String body, List<String> emails) {
    jdbc.sql(
            "INSERT INTO report_outbox (schedule_id, title, body, recipients, created_at)"
                + " VALUES (?, ?, ?, ?, ?)")
        .params(
            itemId,
            subject.length() > 200 ? subject.substring(0, 200) : subject,
            body,
            String.join(",", emails),
            Timestamp.from(clock.instant()))
        .update();
  }
}
