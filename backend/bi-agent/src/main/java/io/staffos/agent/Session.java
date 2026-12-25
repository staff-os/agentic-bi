package io.staffos.agent;

import java.time.Instant;

/**
 * A conversation.
 *
 * @param id session id
 * @param tenant tenant id
 * @param owner user id
 * @param title title
 * @param createdAt creation time
 * @param pinned shown first in the user's history
 */
public record Session(
        String id, String tenant, String owner, String title, Instant createdAt, boolean pinned) {
    public Session(String id, String tenant, String owner, String title, Instant createdAt) {
        this(id, tenant, owner, title, createdAt, false);
    }

    public Session withTitle(String newTitle) {
        return new Session(id, tenant, owner, newTitle, createdAt, pinned);
    }

    public Session withPinned(boolean pin) {
        return new Session(id, tenant, owner, title, createdAt, pin);
    }
}
