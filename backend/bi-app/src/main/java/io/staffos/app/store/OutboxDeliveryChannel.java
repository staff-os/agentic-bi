package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.monitor.Channel;
import io.staffos.monitor.TaskCycle;
import io.staffos.scheduler.DeliveryChannel;
import io.staffos.scheduler.RecipientRun;
import io.staffos.scheduler.ReportOutcome;
import io.staffos.scheduler.ReportSchedule;
import io.staffos.scheduler.ReportScheduler;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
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
            JdbcClient jdbc,
            OutboxMail outbox,
            JdbcReportStore reports,
            ReportRecipients recipients) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.reports = reports;
        this.recipients = recipients;
    }

    @Override
    @Transactional
    public Receipt deliver(
            ReportSchedule schedule,
            @Nullable String member,
            ReportOutcome outcome,
            Instant firedAt) {
        String report = reports.save(schedule.id(), firedAt, member, outcome);
        if (member != null) {
            return own(schedule, member, outcome, report, firedAt);
        }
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
            TaskCycle.expect(1);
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

    /** A member's own report goes to that member only, on every channel that reaches them. */
    private Receipt own(
            ReportSchedule schedule,
            String member,
            ReportOutcome outcome,
            String report,
            Instant firedAt) {
        String tenant = schedule.owner().tenant();
        List<String> queued = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        for (Channel c : schedule.channels()) {
            String why = recipients.problem(tenant, member, c);
            if (why != null) {
                notes.add(why + "，未投递" + c.label());
                continue;
            }
            boolean mail = !c.external();
            // Everybody bound to a shared robot reads its messages, so they must not carry figures.
            boolean shared = !mail && recipients.sharesRobot(tenant, member, c);
            outbox.enqueue(
                    new OutboxMail.Entry(
                            schedule.id(),
                            c,
                            mail ? null : tenant,
                            mail ? recipients.email(tenant, member) : member,
                            outcome.title(),
                            mail
                                    ? outcome.body()
                                    : shared ? member + " 的报告已生成，请登录智析 BI 查看。" : summary(outcome),
                            report));
            queued.add(shared ? c.label() + "（多人共用机器人，只发提醒）" : c.label());
        }
        String left = String.join("，", notes);
        if (queued.isEmpty()) {
            throw new BiException(ErrorCode.CONFLICT, "没有可用的投递渠道：" + left);
        }
        String text = String.join("、", queued) + (left.isEmpty() ? "" : "；" + left);
        reports.settle(
                new ReportScheduler.Todo(schedule.id(), firedAt, member),
                new RecipientRun(member, RecipientRun.State.DELIVERED, text, report));
        return new Receipt(report, text);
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
            String why = recipients.problem(tenant, user, channel);
            if (why != null) {
                TaskCycle.expect(1);
                notes.add(user + " " + why + "，未投递" + channel.label());
                continue;
            }
            String first = robots.putIfAbsent(recipients.robot(tenant, user, channel), user);
            if (first != null) {
                notes.add(user + " 与 " + first + " 共用" + channel.label() + "机器人，已合并");
                continue;
            }
            TaskCycle.expect(1);
            outbox.enqueue(
                    new OutboxMail.Entry(
                            schedule.id(),
                            channel,
                            tenant,
                            user,
                            outcome.title(),
                            summary(outcome),
                            report));
        }
        return robots.size();
    }

    /** The conclusion only; claims and figures by dimension stay in the full report. */
    private static String summary(ReportOutcome outcome) {
        String text =
                outcome.body().lines().filter(l -> !l.isBlank()).findFirst().orElse("").strip();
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
