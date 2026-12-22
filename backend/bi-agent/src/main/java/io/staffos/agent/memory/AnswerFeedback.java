package io.staffos.agent.memory;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * What a user said about one answer.
 *
 * @param sessionId conversation
 * @param seq the answer's event sequence number
 * @param tenant tenant
 * @param owner who asked
 * @param question the words that were asked
 * @param standalone the same question without context, to ask it again
 * @param understood how it was understood
 * @param rating up or down
 * @param reason metric, filter, time, number or other; down ratings only
 * @param comment free text; down ratings only
 * @param modelVersion semantic model the answer was computed with; null when it was not recorded
 * @param createdAt first rated
 * @param updatedAt last changed
 */
public record AnswerFeedback(
    String sessionId,
    long seq,
    String tenant,
    String owner,
    String question,
    String standalone,
    String understood,
    String rating,
    @Nullable String reason,
    @Nullable String comment,
    @Nullable Long modelVersion,
    Instant createdAt,
    Instant updatedAt) {}
