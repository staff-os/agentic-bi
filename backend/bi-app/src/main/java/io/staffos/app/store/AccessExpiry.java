package io.staffos.app.store;

import io.staffos.common.Ids;
import io.staffos.monitor.InboxMessage;
import io.staffos.monitor.InboxStore;
import io.staffos.monitor.MessageBody;
import io.staffos.monitor.MessageBody.MessageAction;
import io.staffos.monitor.MessageBody.MessageBlock;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 临时权限到期前提醒本人。只负责提醒，权限是否失效由每次请求时的时间判断决定。 */
@Component
public class AccessExpiry {
    static final Duration AHEAD = Duration.ofDays(3);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final JdbcClient jdbc;
    private final InboxStore inbox;
    private final Clock clock;
    private final ZoneId zone;

    public AccessExpiry(JdbcClient jdbc, InboxStore inbox, Clock clock, ZoneId zone) {
        this.jdbc = jdbc;
        this.inbox = inbox;
        this.clock = clock;
        this.zone = zone;
    }

    private record Ending(
            String tenant, String group, String groupName, String user, Instant endsAt) {}

    /** 提醒三天内到期的临时权限，每次授权或续期只提醒一次。返回提醒的人数。 */
    @Transactional
    public int tick() {
        Instant now = clock.instant();
        var ending =
                jdbc.sql(
                                "SELECT m.tenant,m.group_id,g.name,m.user_id,m.ends_at FROM"
                                    + " perm_membership m JOIN perm_group g ON g.tenant=m.tenant"
                                    + " AND g.id=m.group_id WHERE m.notified_at IS NULL AND"
                                    + " m.starts_at<=? AND m.ends_at>? AND m.ends_at<=?")
                        .params(
                                Timestamp.from(now),
                                Timestamp.from(now),
                                Timestamp.from(now.plus(AHEAD)))
                        .query((rs, i) ->
                                new Ending(
                                        rs.getString(1),
                                        rs.getString(2),
                                        rs.getString(3),
                                        rs.getString(4),
                                        rs.getTimestamp(5).toInstant()))
                        .list();
        int sent = 0;
        for (Ending e : ending) {
            // 期间续期会改变到期时间，此时留给下一轮判断
            int marked =
                    jdbc.sql(
                                    "UPDATE perm_membership SET notified_at=? WHERE tenant=? AND"
                                        + " group_id=? AND user_id=? AND ends_at=? AND notified_at"
                                        + " IS NULL")
                            .params(
                                    Timestamp.from(now),
                                    e.tenant(),
                                    e.group(),
                                    e.user(),
                                    Timestamp.from(e.endsAt()))
                            .update();
            if (marked == 1) {
                inbox.add(message(e, now));
                sent++;
            }
        }
        return sent;
    }

    private InboxMessage message(Ending e, Instant now) {
        String until = TIME.format(e.endsAt().atZone(zone));
        var body =
                new MessageBody(
                        List.of(
                                MessageBlock.text(
                                        null, "你在「" + e.groupName() + "」的临时权限将于 " + until + " 到期。"),
                                MessageBlock.note(
                                        "到期后", "通过它看到的数据会立即不可见，包括问数、看板、订阅、告警和周报。需要继续使用请提前申请续期。")),
                        List.of(new MessageAction("renew_access", "申请续期", e.group())));
        return new InboxMessage(
                Ids.newId("msg"),
                e.tenant(),
                e.user(),
                InboxMessage.Kind.SYSTEM,
                null,
                "access:" + e.group() + ":" + e.endsAt().toEpochMilli(),
                "【权限】「" + e.groupName() + "」的临时权限即将到期",
                body,
                now,
                null);
    }
}
