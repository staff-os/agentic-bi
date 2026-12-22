package io.staffos.app.store;

import io.staffos.app.store.ExternalSnapshots.Reason;
import io.staffos.app.store.SnapshotRuns.Run;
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

/** 外部快照定时刷新失败时，向数据源所属租户的数据管理员发送消息中心通知。 */
@Component
class SnapshotAlerts {
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

  private final UserDirectory users;
  private final InboxStore inbox;
  private final Clock clock;
  private final ZoneId zone;

  SnapshotAlerts(UserDirectory users, InboxStore inbox, Clock clock, ZoneId zone) {
    this.users = users;
    this.inbox = inbox;
    this.clock = clock;
    this.zone = zone;
  }

  /** 去重键取本轮失败的开始时间，因此连续失败只产生一条消息，恢复后再次失败会重新通知。 */
  void failed(DataSourceRecord source, Run run, Reason reason) {
    Instant since = run.failingSince();
    Instant success = run.succeededAt();
    var body =
        new MessageBody(
            List.of(
                MessageBlock.text(null, "数据源「" + source.name() + "」定时刷新失败，已保留原快照。"),
                MessageBlock.note("原因", reason.text()),
                MessageBlock.note(
                    "最近一次成功", success == null ? "暂无记录" : TIME.format(success.atZone(zone))),
                MessageBlock.note("影响", "依赖它的问数、看板、订阅和告警会继续使用旧数据。恢复前不再重复提醒，最新结果见数据源详情。")),
            List.of(new MessageAction("open_datasource", "查看数据源", source.key())));
    for (String user : stewards(source.tenant())) {
      inbox.add(
          new InboxMessage(
              Ids.newId("msg"),
              source.tenant(),
              user,
              InboxMessage.Kind.SYSTEM,
              null,
              "snapshot:" + source.key() + ":" + (since == null ? 0 : since.toEpochMilli()),
              "【数据源】「" + source.name() + "」定时刷新失败",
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
