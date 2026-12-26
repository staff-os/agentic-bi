package io.staffos.monitor;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.directory.UserProfile;
import io.staffos.dashboard.DashboardService;
import io.staffos.dashboard.DashboardService.DashboardView;
import io.staffos.dashboard.DashboardSpec;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.dashboard.FilterState;
import io.staffos.monitor.MessageBody.MessageAction;
import io.staffos.monitor.MessageBody.MessageBlock;
import io.staffos.monitor.MonitorRun.RecipientResult;
import io.staffos.monitor.MonitorRun.Status;
import io.staffos.monitor.MonitorSpec.SubscriptionSpec;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Sends a dashboard digest to each recipient, computed with that recipient's permissions. */
final class SubscriptionRunner {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MM-dd");

    private final DashboardService dashboards;
    private final Deliverer deliverer;
    private final ZoneId zone;

    SubscriptionRunner(DashboardService dashboards, Deliverer deliverer, ZoneId zone) {
        this.dashboards = dashboards;
        this.deliverer = deliverer;
        this.zone = zone;
    }

    /**
     * Runs one subscription.
     *
     * @param item the subscription
     * @param owner the creator's profile
     * @param recipients profile lookup; an exception explains why a recipient is skipped
     * @param firedAt schedule time (or click time)
     * @param footer blocks added under every message (data freshness)
     * @return overall status, summary and per-recipient results
     */
    RunOutcome run(
            MonitorItem item,
            UserProfile owner,
            Function<String, UserProfile> recipients,
            Instant firedAt,
            List<MessageBlock> footer) {
        SubscriptionSpec spec = (SubscriptionSpec) item.spec();
        DashboardSpec board;
        try {
            DashboardView v = dashboards.get(owner.scope(), spec.dashboard());
            board = v.published();
        } catch (BiException e) {
            return RunOutcome.failed("看板不存在或创建人已无法查看");
        }
        if (board == null) {
            return RunOutcome.failed("看板尚未发布");
        }
        List<Widget> widgets =
                spec.widgets().isEmpty()
                        ? board.widgets()
                        : board.widgets().stream()
                                .filter(w -> spec.widgets().contains(w.id()))
                                .toList();
        if (widgets.stream().anyMatch(Widget::goal)) {
            return RunOutcome.failed("目标进度暂不支持订阅，请调整组件范围");
        }
        if (widgets.isEmpty()) {
            return RunOutcome.failed("所选组件已从看板中删除");
        }
        String title = "【订阅】" + item.name() + " · " + DAY.format(firedAt.atZone(zone));
        List<RecipientResult> results = new ArrayList<>();
        for (String user : spec.recipients()) {
            UserProfile p;
            try {
                p = recipients.apply(user);
            } catch (BiException e) {
                results.add(new RecipientResult(user, Status.SKIPPED, e.getMessage()));
                continue;
            }
            results.add(send(item, spec, widgets, p, new Heading(title, firedAt, footer)));
        }
        return RunOutcome.of(results, false);
    }

    private RecipientResult send(
            MonitorItem item,
            SubscriptionSpec spec,
            List<Widget> widgets,
            UserProfile p,
            Heading h) {
        String user = p.userId();
        try {
            if (dashboards.get(p.scope(), spec.dashboard()).published() == null) {
                return new RecipientResult(user, Status.SKIPPED, "无法查看该看板");
            }
        } catch (BiException e) {
            return new RecipientResult(user, Status.SKIPPED, "无法查看该看板");
        }
        FilterState filters =
                new FilterState(
                        spec.filters().time(),
                        spec.filters().dimensions(),
                        java.util.Map.of(),
                        false,
                        false);
        List<MessageBlock> blocks = new ArrayList<>();
        int dataWidgets = 0;
        int withData = 0;
        int errors = 0;
        for (Widget w : widgets) {
            String name = w.title().isBlank() ? "未命名组件" : w.title();
            String text = w.text();
            if (w.textual()) {
                if (text != null) {
                    blocks.add(MessageBlock.text(w.title().isBlank() ? null : w.title(), text));
                }
                continue;
            }
            dataWidgets++;
            try {
                var data = dashboards.data(p.scope(), spec.dashboard(), w.id(), filters);
                if (Digest.hasData(data.result())) {
                    withData++;
                }
                blocks.add(Digest.widget(w, data));
                var quality = data.result().quality();
                if (quality != null && quality.needsAttention()) {
                    blocks.add(MessageBlock.note(name, quality.note()));
                }
                data.notices().forEach(n -> blocks.add(MessageBlock.note(name, n)));
            } catch (BiException e) {
                if (e.code() == ErrorCode.PERMISSION_DENIED) {
                    blocks.add(MessageBlock.note(name, e.getMessage()));
                } else {
                    errors++;
                    blocks.add(MessageBlock.note(name, "取数失败：" + e.getMessage()));
                }
            } catch (RuntimeException e) {
                errors++;
                blocks.add(MessageBlock.note(name, "取数失败"));
            }
        }
        if (dataWidgets > 0 && errors == dataWidgets) {
            return new RecipientResult(user, Status.FAILED, "所有组件取数失败");
        }
        if (spec.skipEmpty() && dataWidgets > 0 && withData == 0) {
            return new RecipientResult(user, Status.SKIPPED, "所有组件都没有数据，未发送");
        }
        blocks.addAll(h.footer());
        MessageBody body =
                new MessageBody(
                        blocks,
                        List.of(new MessageAction("open_dashboard", "打开看板", spec.dashboard())));
        Deliverer.Result r =
                deliverer.deliver(
                        p,
                        spec.channels(),
                        InboxMessage.Kind.SUBSCRIPTION,
                        item.id(),
                        "sub:" + item.id() + ":" + h.firedAt().getEpochSecond(),
                        h.title(),
                        body);
        if (!r.delivered()) {
            return new RecipientResult(user, Status.SKIPPED, r.note());
        }
        return new RecipientResult(user, Status.SENT, r.note());
    }

    /** What every recipient's message shares. */
    private record Heading(String title, Instant firedAt, List<MessageBlock> footer) {}
}
