package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.monitor.Channel;
import io.staffos.scheduler.DeliveryChannel;
import io.staffos.scheduler.ReportOutcome;
import io.staffos.scheduler.ReportSchedule;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps the full report and puts one message per target in the outbox, in one transaction. E-mail
 * carries the full text; enterprise messages carry the conclusion, and the relay adds the link.
 */
@Component
public class OutboxDeliveryChannel implements DeliveryChannel {
  private static final int MAX_SUMMARY = 200;

  private final JdbcClient jdbc;
  private final OutboxMail outbox;
  private final JdbcReportStore reports;
  private final ReportRecipients recipients;

  public OutboxDeliveryChannel(
      JdbcClient jdbc, OutboxMail outbox, JdbcReportStore reports, ReportRecipients recipients) {
    this.jdbc = jdbc;
    this.outbox = outbox;
    this.reports = reports;
    this.recipients = recipients;
  }

  @Override
  @Transactional
  public Receipt deliver(ReportSchedule schedule, ReportOutcome outcome, Instant firedAt) {
    String report = reports.save(schedule.id(), firedAt, outcome);
    List<String> queued = new ArrayList<>();
    List<String> notes = new ArrayList<>();
    for (Channel c : schedule.channels()) {
      if (c.external()) {
        int sent = push(schedule, outcome, report, c, notes);
        if (sent > 0) {
          queued.add(c.label() + " " + sent + " 条");
        }
        continue;
      }
      outbox.enqueue(
          new OutboxMail.Entry(
              schedule.id(),
              c,
              null,
              String.join(",", schedule.recipients()),
              outcome.title(),
              outcome.body(),
              report));
      queued.add(c.label() + " " + schedule.recipients().size() + " 个收件人");
    }
    String left = notes.isEmpty() ? "" : "；" + String.join("，", notes);
    if (queued.isEmpty()) {
      throw new BiException(ErrorCode.CONFLICT, "没有可投递的接收人" + left);
    }
    boolean mailOnly = schedule.channels().equals(List.of(Channel.EMAIL));
    return new Receipt(
        report,
        mailOnly
            ? "已提交发件箱，收件人数  " + schedule.recipients().size()
            : "已提交发件箱：" + String.join("、", queued) + left);
  }

  /** Every member gets the same text, so members who share a robot get one message. */
  private int push(
      ReportSchedule schedule,
      ReportOutcome outcome,
      String report,
      Channel channel,
      List<String> notes) {
    String tenant = schedule.owner().tenant();
    Map<String, String> robots = new LinkedHashMap<>();
    for (String user : schedule.members()) {
      String why =
          recipients.pushReady() ? recipients.problem(tenant, user, channel) : "未配置站内链接的访问地址";
      if (why != null) {
        notes.add(user + " " + why + "，未投递" + channel.label());
        continue;
      }
      String first = robots.putIfAbsent(recipients.robot(tenant, user, channel), user);
      if (first != null) {
        notes.add(user + " 与 " + first + " 共用" + channel.label() + "机器人，已合并");
        continue;
      }
      outbox.enqueue(
          new OutboxMail.Entry(
              schedule.id(), channel, tenant, user, outcome.title(), summary(outcome), report));
    }
    return robots.size();
  }

  /** The conclusion only; claims and figures by dimension stay in the full report. */
  private static String summary(ReportOutcome outcome) {
    String text = outcome.body().lines().filter(l -> !l.isBlank()).findFirst().orElse("").strip();
    return text.codePointCount(0, text.length()) <= MAX_SUMMARY
        ? text
        : text.substring(0, text.offsetByCodePoints(0, MAX_SUMMARY)) + "…";
  }

  /** How many messages a schedule has queued. */
  public int queued(String scheduleId) {
    return jdbc.sql("SELECT COUNT(*) FROM report_outbox WHERE schedule_id = ?")
        .param(scheduleId)
        .query(Integer.class)
        .single();
  }
}
