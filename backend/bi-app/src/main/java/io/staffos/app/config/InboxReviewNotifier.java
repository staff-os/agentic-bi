package io.staffos.app.config;

import io.staffos.common.Ids;
import io.staffos.modeling.DatasetRecord;
import io.staffos.modeling.DatasetReviews;
import io.staffos.modeling.ReviewState.Finding;
import io.staffos.modeling.ReviewState.Kind;
import io.staffos.monitor.InboxMessage;
import io.staffos.monitor.InboxStore;
import io.staffos.monitor.MessageBody;
import io.staffos.monitor.MessageBody.MessageAction;
import io.staffos.monitor.MessageBody.MessageBlock;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tells those who edit a dataset, in their inboxes, that its data changed. New values are counted,
 * not named: whoever gets the message may no longer be allowed to see them.
 */
final class InboxReviewNotifier implements DatasetReviews.Notifier {
  private final InboxStore inbox;
  private final Clock clock;

  InboxReviewNotifier(InboxStore inbox, Clock clock) {
    this.inbox = inbox;
    this.clock = clock;
  }

  @Override
  public void found(DatasetRecord dataset, List<Finding> fresh) {
    String name = dataset.draft().name();
    List<MessageBlock> blocks = new ArrayList<>();
    blocks.add(MessageBlock.text(null, "数据集「" + name + "」的数据有变化，需要复核："));
    Map<String, Integer> values = new LinkedHashMap<>();
    for (Finding f : fresh) {
      if (f.kind() == Kind.TYPE) {
        blocks.add(
            MessageBlock.text(null, "· 字段「" + f.name() + "」的类型由 " + f.was() + " 变为 " + f.now()));
      } else {
        values.merge(f.name(), 1, Integer::sum);
      }
    }
    values.forEach((dimension, n) ->
        blocks.add(MessageBlock.text(null, "· 维度「" + dimension + "」出现 " + n + " 个未登记的取值")));
    blocks.add(MessageBlock.note("影响", "类型变化可能让筛选和合计出错；未登记的取值在问数中可能识别不到。请打开数据集处理或忽略。"));
    MessageBody body =
        new MessageBody(blocks, List.of(new MessageAction("open_dataset", "打开数据集", dataset.key())));
    LocalDate day = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    Set<String> people = new LinkedHashSet<>(List.of(dataset.createdBy(), dataset.updatedBy()));
    people.removeIf(p -> p.isBlank() || p.equals("system"));
    for (String user : people) {
      inbox.add(
          new InboxMessage(
              Ids.newId("msg"),
              dataset.tenant(),
              user,
              InboxMessage.Kind.SYSTEM,
              null,
              "review:" + dataset.key() + ":" + day,
              "【系统】数据集「" + name + "」需要复核",
              body,
              clock.instant(),
              null));
    }
  }
}
