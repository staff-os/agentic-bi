package io.staffos.monitor;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Users' inbox messages. */
public interface InboxStore {

    /**
     * Adds a message unless the user already has one with the same dedup key.
     *
     * @return whether it was added
     */
    boolean add(InboxMessage message);

    /** A user's messages, newest first. */
    default List<InboxMessage> list(
            String tenant, String user, InboxMessage.@Nullable Kind kind, int limit) {
        return list(tenant, user, kind, false, limit);
    }

    /** 按类型和未读状态筛选后，再取最近的消息。 */
    List<InboxMessage> list(
            String tenant,
            String user,
            InboxMessage.@Nullable Kind kind,
            boolean unreadOnly,
            int limit);

    int unread(String tenant, String user);

    /** Marks one message read; false when the user has no such message. */
    boolean markRead(String tenant, String user, String id, Instant at);

    /** 将收件人自己的消息标为未读，找不到消息时返回 false。 */
    boolean markUnread(String tenant, String user, String id);

    /** Marks all of a user's messages read; returns how many changed. */
    int markAllRead(String tenant, String user, Instant at);

    /** Deletes messages older than {@code before}. */
    int purge(Instant before);
}
