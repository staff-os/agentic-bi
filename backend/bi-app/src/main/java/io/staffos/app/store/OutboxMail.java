package io.staffos.app.store;

import io.staffos.monitor.Channel;
import io.staffos.monitor.MailOutbox;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** The outbox shared by subscriptions, alerts and scheduled reports. */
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
        enqueue(new Entry(item, channel, tenant, user, title, text, null));
    }

    @Override
    public void send(String itemId, String subject, String body, List<String> emails) {
        enqueue(
                new Entry(
                        itemId,
                        Channel.EMAIL,
                        null,
                        String.join(",", emails),
                        subject,
                        body,
                        null));
    }

    /**
     * One message to queue.
     *
     * @param item subscription, alert or report schedule
     * @param channel e-mail or an enterprise channel
     * @param tenant tenant of the route; null for e-mail
     * @param recipients addresses separated by commas, or one user id
     * @param title subject, cut to the column's 200 characters
     * @param text message text
     * @param report the weekly report it announces, or null
     */
    record Entry(
            String item,
            Channel channel,
            @Nullable String tenant,
            String recipients,
            String title,
            String text,
            @Nullable String report) {}

    void enqueue(Entry e) {
        var key = io.staffos.monitor.TaskCycle.current(e.item());
        jdbc.sql(
                        "INSERT INTO"
                            + " report_outbox(schedule_id,title,body,recipients,created_at,channel,route_tenant,report_id,diagnostic_due,diagnostic_manual)"
                            + " VALUES(?,?,?,?,?,?,?,?,?,?)")
                .params(
                        e.item(),
                        e.title().substring(0, Math.min(e.title().length(), 200)),
                        e.text(),
                        e.recipients(),
                        Timestamp.from(clock.instant()),
                        e.channel().name(),
                        e.tenant(),
                        e.report(),
                        key == null ? null : Timestamp.from(key.due()),
                        key == null ? null : key.manual())
                .update();
    }
}
