package io.staffos.app.store;

import io.staffos.monitor.Channel;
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

  private final EnterprisePush push;

  public OutboxMail(JdbcClient jdbc, Clock clock, EnterprisePush push) {
    this.push = push;
    this.jdbc = jdbc;
    this.clock = clock;
  }

  @Override
  public boolean configured(String tenant, String user, Channel channel) {
    return push.route(tenant, user, channel).isPresent();
  }

  @Override
  public void push(
      String item, String tenant, String user, Channel channel, String title, String text) {
    jdbc.sql(
            "INSERT INTO report_outbox(schedule_id,title,body,recipients,created_at,channel,route_tenant) VALUES(?,?,?,?,?,?,?)")
        .params(
            item,
            title.substring(0, Math.min(title.length(), 200)),
            text,
            user,
            Timestamp.from(clock.instant()),
            channel.name(),
            tenant)
        .update();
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
