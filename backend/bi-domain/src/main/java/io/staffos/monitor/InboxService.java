package io.staffos.monitor;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import java.time.Clock;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** The caller's own inbox. Nobody reads or marks another user's messages. */
public final class InboxService {
    static final int PAGE = 200;

    private final InboxStore store;
    private final Clock clock;

    public InboxService(InboxStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    public List<InboxMessage> list(Scope s, InboxMessage.@Nullable Kind kind) {
        return list(s, kind, false);
    }

    public List<InboxMessage> list(Scope s, InboxMessage.@Nullable Kind kind, boolean unreadOnly) {
        return store.list(s.tenant(), s.userId(), kind, unreadOnly, PAGE);
    }

    public int unread(Scope s) {
        return store.unread(s.tenant(), s.userId());
    }

    public void read(Scope s, String id) {
        if (!store.markRead(s.tenant(), s.userId(), id, clock.instant())) {
            throw new BiException(ErrorCode.NOT_FOUND, "消息不存在");
        }
    }

    public void markUnread(Scope s, String id) {
        if (!store.markUnread(s.tenant(), s.userId(), id)) {
            throw new BiException(ErrorCode.NOT_FOUND, "消息不存在");
        }
    }

    public int readAll(Scope s) {
        return store.markAllRead(s.tenant(), s.userId(), clock.instant());
    }
}
