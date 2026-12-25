package io.staffos.app.store;

import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.common.directory.UserProfile;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.monitor.InboxMessage;
import io.staffos.monitor.InboxStore;
import io.staffos.monitor.MessageBody;
import io.staffos.monitor.MessageBody.MessageAction;
import io.staffos.monitor.MessageBody.MessageBlock;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Predicate;
import org.springframework.stereotype.Component;

/** 向数据源所属租户的数据管理员发送消息中心通知。 */
@Component
public class SourceAlerts {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final UserDirectory users;
    private final InboxStore inbox;
    private final Clock clock;
    private final ZoneId zone;

    SourceAlerts(UserDirectory users, InboxStore inbox, Clock clock, ZoneId zone) {
        this.users = users;
        this.inbox = inbox;
        this.clock = clock;
        this.zone = zone;
    }

    /** 连接巡检连续失败。原因只用固定分类和处理建议，不转述数据库返回的原始错误。 */
    void unreachable(DataSourceRecord source, String title, String hint, Instant since) {
        send(
                source,
                "connection:" + source.key() + ":" + since.toEpochMilli(),
                "无法连接",
                List.of(
                        MessageBlock.text(null, "数据源「" + source.name() + "」连续两次连接检查未通过。"),
                        MessageBlock.note("原因", title + "。" + hint),
                        MessageBlock.note("开始时间", time(since)),
                        MessageBlock.note("影响", "依赖它的问数、看板、订阅和告警可能取数失败。恢复前不再重复提醒，最新状态见数据源详情。")));
    }

    /** 定时同步元数据失败。 */
    public void syncFailed(DataSourceRecord source, String reason, Instant since) {
        send(
                source,
                "sync:" + source.key() + ":" + since.toEpochMilli(),
                "定时同步失败",
                List.of(
                        MessageBlock.text(null, "数据源「" + source.name() + "」定时同步元数据失败，已保留上次同步的表结构。"),
                        MessageBlock.note("原因", reason),
                        MessageBlock.note("影响", "期间的表结构变化不会被发现。恢复前不再重复提醒，最新结果见数据源详情。")));
    }

    String time(Instant at) {
        return TIME.format(at.atZone(zone));
    }

    /** 同一去重键每人只收到一条消息。键中包含本轮失败的开始时间，恢复后再次失败会重新通知。 */
    void send(DataSourceRecord source, String key, String event, List<MessageBlock> blocks) {
        var body =
                new MessageBody(
                        blocks,
                        List.of(new MessageAction("open_datasource", "查看数据源", source.key())));
        for (String user : stewards(source.tenant())) {
            inbox.add(
                    new InboxMessage(
                            Ids.newId("msg"),
                            source.tenant(),
                            user,
                            InboxMessage.Kind.SYSTEM,
                            null,
                            key,
                            "【数据源】「" + source.name() + "」" + event,
                            body,
                            clock.instant(),
                            null));
        }
    }

    /** 租户的数据管理员。没有数据管理员时通知平台管理员，避免失败无人知晓。 */
    private List<String> stewards(String tenant) {
        var all = users.list(tenant).stream().map(UserProfile::scope).toList();
        var found = names(all, s -> s.hasRole(Scope.DATA_STEWARD));
        return found.isEmpty() ? names(all, Scope::isAdmin) : found;
    }

    private static List<String> names(List<Scope> scopes, Predicate<Scope> filter) {
        return scopes.stream().filter(filter).map(Scope::userId).toList();
    }
}
