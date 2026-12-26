package io.staffos.monitor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.jspecify.annotations.Nullable;

final class MemoryInbox implements InboxStore {
    final List<InboxMessage> messages = new ArrayList<>();

    @Override
    public boolean add(InboxMessage m) {
        boolean dup =
                messages.stream()
                        .anyMatch(x ->
                                x.tenant().equals(m.tenant())
                                        && x.user().equals(m.user())
                                        && x.dedupKey().equals(m.dedupKey()));
        if (dup) {
            return false;
        }
        messages.add(m);
        return true;
    }

    @Override
    public List<InboxMessage> list(
            String tenant,
            String user,
            InboxMessage.@Nullable Kind kind,
            boolean unreadOnly,
            int limit) {
        return messages.stream()
                .filter(m -> m.tenant().equals(tenant) && m.user().equals(user))
                .filter(m -> kind == null || m.kind() == kind)
                .filter(m -> !unreadOnly || m.readAt() == null)
                .sorted(Comparator.comparing(InboxMessage::createdAt).reversed())
                .limit(limit)
                .toList();
    }

    @Override
    public int unread(String tenant, String user) {
        return (int)
                messages.stream()
                        .filter(m ->
                                m.tenant().equals(tenant)
                                        && m.user().equals(user)
                                        && m.readAt() == null)
                        .count();
    }

    @Override
    public boolean markRead(String tenant, String user, String id, Instant at) {
        return setReadAt(tenant, user, id, at);
    }

    @Override
    public boolean markUnread(String tenant, String user, String id) {
        return setReadAt(tenant, user, id, null);
    }

    private boolean setReadAt(String tenant, String user, String id, @Nullable Instant at) {
        for (int i = 0; i < messages.size(); i++) {
            InboxMessage m = messages.get(i);
            if (m.id().equals(id) && m.tenant().equals(tenant) && m.user().equals(user)) {
                messages.set(i, withReadAt(m, at));
                return true;
            }
        }
        return false;
    }

    @Override
    public int markAllRead(String tenant, String user, Instant at) {
        int n = 0;
        for (int i = 0; i < messages.size(); i++) {
            InboxMessage m = messages.get(i);
            if (m.tenant().equals(tenant) && m.user().equals(user) && m.readAt() == null) {
                messages.set(i, withReadAt(m, at));
                n++;
            }
        }
        return n;
    }

    @Override
    public int purge(Instant before) {
        int n = messages.size();
        messages.removeIf(m -> m.createdAt().isBefore(before));
        return n - messages.size();
    }

    private static InboxMessage withReadAt(InboxMessage m, @Nullable Instant at) {
        return new InboxMessage(
                m.id(),
                m.tenant(),
                m.user(),
                m.kind(),
                m.itemId(),
                m.dedupKey(),
                m.title(),
                m.body(),
                m.createdAt(),
                at);
    }
}
