package io.staffos.agent.memory;

import java.time.Instant;

/**
 * A question a user keeps to ask again: the words only, answered afresh each time.
 *
 * @param id id
 * @param tenant tenant
 * @param owner user id
 * @param question a question that stands on its own
 * @param createdAt when it was saved
 */
public record SavedQuestion(
        String id, String tenant, String owner, String question, Instant createdAt) {}
