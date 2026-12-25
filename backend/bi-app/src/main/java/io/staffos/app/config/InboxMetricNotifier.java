package io.staffos.app.config;

import io.staffos.common.Ids;
import io.staffos.metrics.MetricNotifier;
import io.staffos.monitor.InboxMessage;
import io.staffos.monitor.InboxStore;
import io.staffos.monitor.MessageBody;
import io.staffos.monitor.MessageBody.MessageAction;
import io.staffos.monitor.MessageBody.MessageBlock;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Tells people about approved, rejected and rolled-back metric calibers in their inboxes. */
final class InboxMetricNotifier implements MetricNotifier {
    private final InboxStore inbox;
    private final Clock clock;

    InboxMetricNotifier(InboxStore inbox, Clock clock) {
        this.inbox = inbox;
        this.clock = clock;
    }

    @Override
    public void notify(Collection<Recipient> recipients, Notice n) {
        String title =
                switch (n.kind()) {
                    case "approved" -> "【指标】「" + n.metricName() + "」的口径已更新为 " + n.version();
                    case "rejected" -> "【指标】「" + n.metricName() + "」的口径修改 " + n.version() + " 被驳回";
                    default -> "【指标】「" + n.metricName() + "」的口径已回滚到 " + n.version();
                };
        List<MessageBlock> blocks = new ArrayList<>();
        String before = n.before();
        if (before != null) {
            blocks.add(MessageBlock.note("原口径", before));
        }
        blocks.add(MessageBlock.note("rejected".equals(n.kind()) ? "提交的口径" : "现口径", n.after()));
        blocks.add(MessageBlock.note("原因", n.reason()));
        String comment = n.comment();
        String by = "rolled_back".equals(n.kind()) ? "操作人" : "评审人";
        blocks.add(
                MessageBlock.text(
                        null, by + "：" + n.by() + (comment == null ? "" : "，意见：" + comment)));
        if ("approved".equals(n.kind()) || "rolled_back".equals(n.kind())) {
            blocks.add(MessageBlock.text(null, "用到这个指标的问数、看板、订阅和告警从现在起按新口径计算。"));
        }
        MessageBody body =
                new MessageBody(
                        blocks, List.of(new MessageAction("open_metric", "查看指标", n.metric())));
        for (Recipient r : recipients) {
            inbox.add(
                    new InboxMessage(
                            Ids.newId("msg"),
                            r.tenant(),
                            r.user(),
                            InboxMessage.Kind.SYSTEM,
                            null,
                            "metric:" + n.kind() + ":" + n.version() + ":" + clock.millis(),
                            title,
                            body,
                            clock.instant(),
                            null));
        }
    }
}
