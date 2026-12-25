package io.staffos.agent.memory;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Feedback on answers, one per answer. */
public interface AnswerFeedbackStore {
    Optional<AnswerFeedback> find(String sessionId, long seq);

    /** Inserts or replaces the feedback on that answer. */
    void save(AnswerFeedback feedback);

    /** A tenant's feedback changed since a time, latest first; all ratings when rating is null. */
    List<AnswerFeedback> recent(String tenant, @Nullable String rating, Instant since, int limit);

    /** Drops feedback last changed before a time. */
    void purgeBefore(Instant time);
}
