package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.monitor.Channel;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class MailQueue {
    /** 投递记录默认返回的条数。 */
    private static final int RECENT = 50;

    /**
     * 一条投递记录。
     *
     * @param recipient 企业消息的接收人。邮件为空，地址见任务的收件人
     * @param reportId 所属周报。看板订阅、告警和升级前的邮件为空
     */
    public record Status(
            long id,
            String state,
            int attempts,
            Instant createdAt,
            Instant sentAt,
            Instant nextAt,
            String error,
            Channel channel,
            @Nullable String recipient,
            @Nullable String reportId) {}

    private record Mail(
            long id,
            String title,
            String body,
            String recipients,
            int attempts,
            Channel channel,
            String tenant,
            @Nullable String report) {}

    private final EnterprisePush push;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final String host;
    private final String from;
    private final String user;
    private final String password;
    private final int port;
    private final boolean tls;

    public MailQueue(
            EnterprisePush push,
            JdbcClient jdbc,
            Clock clock,
            @Value("${bi.smtp.host:}") String host,
            @Value("${bi.smtp.port:587}") int port,
            @Value("${bi.smtp.from:}") String from,
            @Value("${bi.smtp.username:}") String user,
            @Value("${bi.smtp.password:}") String password,
            @Value("${bi.smtp.starttls:true}") boolean tls) {
        this.push = push;
        this.jdbc = jdbc;
        this.clock = clock;
        this.host = host;
        this.port = port;
        this.from = from;
        this.user = user;
        this.password = password;
        this.tls = tls;
    }

    public static void validate(List<String> recipients) {
        if (recipients == null || recipients.isEmpty() || recipients.size() > 50) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请填写 1–50 个收件邮箱");
        }
        for (String value : recipients) {
            try {
                if (value == null
                        || value.length() > 254
                        || value.contains(",")
                        || value.contains("\n")
                        || value.contains("\r")
                        || !new InternetAddress(value, true).getAddress().equals(value)) {
                    throw new MessagingException();
                }
                new InternetAddress(value, true).validate();
            } catch (MessagingException ex) {
                throw new BiException(ErrorCode.INVALID_REQUEST, "收件邮箱格式不正确");
            }
        }
    }

    public List<Status> history(String plan) {
        return history(plan, RECENT);
    }

    public List<Status> history(String plan, int limit) {
        return jdbc.sql(
                        "SELECT"
                            + " id,state,attempts,created_at,sent_at,next_at,last_error,channel,recipients,report_id"
                            + " FROM report_outbox WHERE schedule_id=? ORDER BY id DESC LIMIT ?")
                .params(plan, limit)
                .query((r, i) -> {
                    Channel channel = Channel.valueOf(r.getString(8));
                    return new Status(
                            r.getLong(1),
                            r.getTimestamp(5) != null ? "SENT" : r.getString(2),
                            r.getInt(3),
                            r.getTimestamp(4).toInstant(),
                            instant(r.getTimestamp(5)),
                            instant(r.getTimestamp(6)),
                            r.getString(7),
                            channel,
                            channel.external() ? r.getString(9) : null,
                            r.getString(10));
                })
                .list();
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    public void retry(String plan, long id) {
        if (jdbc.sql(
                                "UPDATE report_outbox SET"
                                    + " state='PENDING',prior_attempts=prior_attempts+attempts,attempts=0,next_at=NULL,last_error=NULL"
                                    + " WHERE id=? AND schedule_id=? AND state='FAILED' AND sent_at"
                                    + " IS NULL")
                        .params(id, plan)
                        .update()
                != 1) {
            throw new BiException(ErrorCode.CONFLICT, "投递记录不存在或已重试");
        }
    }

    @Scheduled(fixedDelayString = "${bi.smtp.interval:PT30S}")
    @SchedulerLock(name = "smtp-outbox", lockAtMostFor = "PT10M")
    public void dispatch() {
        var batch =
                jdbc.sql(
                                "SELECT"
                                    + " id,title,body,recipients,attempts,channel,route_tenant,report_id"
                                    + " FROM report_outbox WHERE (channel<>'EMAIL' OR ?=1) AND"
                                    + " sent_at IS NULL AND state IN ('PENDING','RETRY','SENDING')"
                                    + " AND (next_at IS NULL OR next_at<=?) ORDER BY id LIMIT 20")
                        .params(
                                host.isBlank() || from.isBlank() ? 0 : 1,
                                Timestamp.from(clock.instant()))
                        .query((r, i) ->
                                new Mail(
                                        r.getLong(1),
                                        r.getString(2),
                                        r.getString(3),
                                        r.getString(4),
                                        r.getInt(5),
                                        Channel.valueOf(r.getString(6)),
                                        r.getString(7),
                                        r.getString(8)))
                        .list();
        for (Mail mail : batch) {
            Instant now = clock.instant();
            if (jdbc.sql(
                                    "UPDATE report_outbox SET"
                                            + " state='SENDING',attempts=attempts+1,next_at=? WHERE"
                                            + " id=? AND sent_at IS NULL AND state<>'FAILED' AND"
                                            + " attempts=? AND (next_at IS NULL OR next_at<=?)")
                            .params(
                                    Timestamp.from(now.plusSeconds(300)),
                                    mail.id(),
                                    mail.attempts(),
                                    Timestamp.from(now))
                            .update()
                    != 1) {
                continue;
            }
            try {
                if (mail.channel() == Channel.EMAIL) {
                    send(mail);
                } else {
                    push.send(
                            mail.tenant(),
                            mail.recipients(),
                            mail.channel(),
                            mail.title(),
                            mail.body(),
                            mail.id(),
                            mail.report());
                }
            } catch (MessagingException | RuntimeException | java.io.IOException ex) {
                boolean terminal = mail.attempts() >= 3;
                jdbc.sql(
                                "UPDATE report_outbox SET state=?,next_at=?,last_error=? WHERE id=?"
                                        + " AND attempts=?")
                        .params(
                                terminal ? "FAILED" : "RETRY",
                                terminal
                                        ? null
                                        : Timestamp.from(now.plusSeconds(60L << mail.attempts())),
                                ex.getClass().getSimpleName(),
                                mail.id(),
                                mail.attempts() + 1)
                        .update();
                continue;
            }
            jdbc.sql(
                            "UPDATE report_outbox SET"
                                + " state='SENT',sent_at=?,next_at=NULL,last_error=NULL WHERE id=?")
                    .params(Timestamp.from(clock.instant()), mail.id())
                    .update();
        }
    }

    private void send(Mail mail) throws MessagingException {
        Properties props = new Properties();
        for (String key : List.of("timeout", "connectiontimeout", "writetimeout")) {
            props.setProperty("mail.smtp." + key, "10000");
        }
        props.setProperty("mail.smtp.starttls.enable", Boolean.toString(tls));
        props.setProperty("mail.smtp.starttls.required", Boolean.toString(tls));
        props.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        props.setProperty("mail.smtp.auth", Boolean.toString(!user.isBlank()));
        Session session = Session.getInstance(props);
        MimeMessage msg = new MimeMessage(session);
        msg.setFrom(new InternetAddress(from, true));
        msg.setSubject(mail.title(), "UTF-8");
        msg.setText(mail.body(), "UTF-8");
        msg.saveChanges();
        var addresses = InternetAddress.parse(mail.recipients(), true);
        try (Transport transport = session.getTransport("smtp")) {
            transport.connect(
                    host, port, user.isBlank() ? null : user, user.isBlank() ? null : password);
            transport.sendMessage(msg, addresses);
        }
    }
}
