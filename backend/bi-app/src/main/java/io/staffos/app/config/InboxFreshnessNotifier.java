package io.staffos.app.config;

import io.staffos.common.Ids;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.freshness.FreshnessNotifier;
import io.staffos.modeling.DatasetRecord;
import io.staffos.modeling.DatasetStore;
import io.staffos.monitor.InboxMessage;
import io.staffos.monitor.InboxStore;
import io.staffos.monitor.MessageBody;
import io.staffos.monitor.MessageBody.MessageAction;
import io.staffos.monitor.MessageBody.MessageBlock;
import io.staffos.semantic.model.Dataset;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Tells the people who look after a dataset and its data source, in their inboxes, that a sync
 * found the structure the dataset uses gone.
 */
final class InboxFreshnessNotifier implements FreshnessNotifier {
  private final InboxStore inbox;
  private final DataSourceService sources;
  private final DatasetStore datasets;
  private final Clock clock;

  InboxFreshnessNotifier(
      InboxStore inbox, DataSourceService sources, DatasetStore datasets, Clock clock) {
    this.inbox = inbox;
    this.sources = sources;
    this.datasets = datasets;
    this.clock = clock;
  }

  @Override
  public void structureChanged(
      String tenant,
      String dataSource,
      String dataSourceName,
      Dataset dataset,
      List<String> problems) {
    Set<String> people = new LinkedHashSet<>();
    datasets
        .find(dataset.key())
        .ifPresent((DatasetRecord r) -> {
          people.add(r.createdBy());
          people.add(r.updatedBy());
        });
    DataSourceRecord source = sources.get(tenant, dataSource);
    people.add(source.updatedBy());
    people.add(source.createdBy());
    people.removeIf(p -> p.isBlank() || p.equals("system"));
    List<MessageBlock> blocks = new ArrayList<>();
    blocks.add(
        MessageBlock.text(
            null, "数据源「" + dataSourceName + "」的定时同步发现，数据集「" + dataset.name() + "」用到的结构已不存在："));
    for (String p : problems) {
      blocks.add(MessageBlock.text(null, "· " + p));
    }
    blocks.add(MessageBlock.note("影响", "用到这些字段的问数、看板组件、订阅和告警会取数失败，请在数据集中调整后重新发布。"));
    MessageBody body =
        new MessageBody(blocks, List.of(new MessageAction("open_dataset", "打开数据集", dataset.key())));
    LocalDate day = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    for (String user : people) {
      inbox.add(
          new InboxMessage(
              Ids.newId("msg"),
              tenant,
              user,
              InboxMessage.Kind.SYSTEM,
              null,
              "struct:" + dataset.key() + ":" + day,
              "【系统】数据集「" + dataset.name() + "」受数据源结构变更影响",
              body,
              clock.instant(),
              null));
    }
  }
}
