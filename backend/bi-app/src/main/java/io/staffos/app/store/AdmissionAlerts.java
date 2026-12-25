package io.staffos.app.store;

import io.staffos.common.Ids;
import io.staffos.common.directory.UserDirectory;
import io.staffos.monitor.InboxMessage;
import io.staffos.monitor.InboxStore;
import io.staffos.monitor.MessageBody;
import io.staffos.monitor.MessageBody.MessageBlock;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Component;

/** 自动化能力被系统退回时通知本租户的管理员。 */
@Component
public class AdmissionAlerts {
    private final UserDirectory users;
    private final InboxStore inbox;
    private final Clock clock;

    AdmissionAlerts(UserDirectory users, InboxStore inbox, Clock clock) {
        this.users = users;
        this.inbox = inbox;
        this.clock = clock;
    }

    /** 每次退回每人只收到一条，{@code key} 中包含版本号。 */
    public void returned(String tenant, String key, String name, String why, String effect) {
        var body =
                new MessageBody(
                        List.of(
                                MessageBlock.text(null, "「" + name + "」已自动退回观察状态。"),
                                MessageBlock.note("原因", why),
                                MessageBlock.note("影响", effect),
                                MessageBlock.note("后续", "观察重新计时。达到条件后，可在「口径治理」中再次启用。")),
                        List.of());
        for (var user : users.list(tenant)) {
            if (user.scope().isAdmin()) {
                inbox.add(
                        new InboxMessage(
                                Ids.newId("msg"),
                                tenant,
                                user.userId(),
                                InboxMessage.Kind.SYSTEM,
                                null,
                                "admission:" + key,
                                "【自动化】「" + name + "」已自动退回",
                                body,
                                clock.instant(),
                                null));
            }
        }
    }
}
