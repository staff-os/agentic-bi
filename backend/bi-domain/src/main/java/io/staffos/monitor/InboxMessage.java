package io.staffos.monitor;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One message in a user's inbox.
 *
 * @param id id
 * @param tenant tenant
 * @param user recipient
 * @param kind subscription digest, alert or system notice
 * @param itemId the subscription or rule it came from, or null
 * @param dedupKey a second message with the same key is not added
 * @param title title
 * @param body content and actions
 * @param createdAt when it arrived
 * @param readAt when it was read, or null
 */
public record InboxMessage(
        String id,
        String tenant,
        String user,
        Kind kind,
        @Nullable String itemId,
        String dedupKey,
        String title,
        MessageBody body,
        Instant createdAt,
        @Nullable Instant readAt) {

    /** Message kinds. */
    public enum Kind {
        SUBSCRIPTION,
        ALERT,
        SYSTEM
    }
}
