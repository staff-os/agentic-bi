package io.staffos.monitor;

import io.staffos.common.Ids;
import io.staffos.common.directory.UserProfile;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Puts a message in a recipient's inbox and, when asked, in the mail outbox. */
final class Deliverer {
    private final InboxStore inbox;
    private final MailOutbox mail;
    private final Clock clock;

    Deliverer(InboxStore inbox, MailOutbox mail, Clock clock) {
        this.inbox = inbox;
        this.mail = mail;
        this.clock = clock;
    }

    /**
     * What happened to one message.
     *
     * @param delivered it reached at least one channel
     * @param duplicate the inbox already had it (same dedup key)
     * @param note how it went, for the run record
     */
    record Result(boolean delivered, boolean duplicate, @Nullable String note) {}

    Result deliver(
            UserProfile to,
            Set<Channel> channels,
            InboxMessage.Kind kind,
            @Nullable String itemId,
            String dedupKey,
            String title,
            MessageBody body) {
        TaskCycle.expect(channels.size());
        boolean any = false;
        boolean duplicate = false;
        String note = null;
        if (channels.contains(Channel.INBOX)) {
            boolean added =
                    inbox.add(
                            new InboxMessage(
                                    Ids.newId("msg"),
                                    to.tenant(),
                                    to.userId(),
                                    kind,
                                    itemId,
                                    dedupKey,
                                    title,
                                    body,
                                    clock.instant(),
                                    null));
            any = true;
            duplicate = !added;
            if (added) {
                TaskCycle.deposited();
            }
        }
        if (channels.contains(Channel.EMAIL) && !duplicate) {
            String email = to.email();
            if (email == null || email.isBlank()) {
                note = "收件人没有邮箱，未发邮件";
            } else {
                mail.send(itemId == null ? "system" : itemId, title, body.plain(), List.of(email));
                any = true;
            }
        }
        if (!duplicate) {
            for (Channel c : channels) {
                if (!c.external()) {
                    continue;
                }
                if (mail.configured(to.tenant(), to.userId(), c)) {
                    mail.push(
                            itemId == null ? "system" : itemId,
                            to.tenant(),
                            to.userId(),
                            c,
                            title,
                            body.plain());
                    any = true;
                } else {
                    note = "收件人的企业推送渠道未配置";
                }
            }
        }
        return new Result(any, duplicate, note);
    }
}
