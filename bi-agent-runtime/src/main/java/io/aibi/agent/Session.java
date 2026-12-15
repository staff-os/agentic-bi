package io.aibi.agent;

import java.time.Instant;

/**
 * A conversation.
 *
 * @param id session id
 * @param tenant tenant id
 * @param owner user id
 * @param title title
 * @param createdAt creation time
 */
public record Session(String id, String tenant, String owner, String title, Instant createdAt) {}
