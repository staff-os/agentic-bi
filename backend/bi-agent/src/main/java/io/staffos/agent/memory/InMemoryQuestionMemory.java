package io.staffos.agent.memory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/** Saved questions and feedback in memory, for tests and the database-less demo. */
public final class InMemoryQuestionMemory implements SavedQuestionStore, AnswerFeedbackStore {
    private final Map<String, SavedQuestion> saved = new ConcurrentHashMap<>();
    private final Map<String, AnswerFeedback> feedback = new ConcurrentHashMap<>();

    @Override
    public List<SavedQuestion> list(String tenant, String owner) {
        List<SavedQuestion> out = new ArrayList<>();
        saved.values().stream()
                .filter(q -> q.tenant().equals(tenant) && q.owner().equals(owner))
                .sorted(Comparator.comparing(SavedQuestion::createdAt).reversed())
                .forEach(out::add);
        return out;
    }

    @Override
    public Optional<SavedQuestion> find(String tenant, String owner, String question) {
        return list(tenant, owner).stream().filter(q -> q.question().equals(question)).findFirst();
    }

    @Override
    public void save(SavedQuestion question) {
        saved.put(question.id(), question);
    }

    @Override
    public boolean delete(String tenant, String owner, String id) {
        SavedQuestion q = saved.get(id);
        if (q == null || !q.tenant().equals(tenant) || !q.owner().equals(owner)) {
            return false;
        }
        saved.remove(id);
        return true;
    }

    private static String key(String sessionId, long seq) {
        return sessionId + "#" + seq;
    }

    @Override
    public Optional<AnswerFeedback> find(String sessionId, long seq) {
        return Optional.ofNullable(feedback.get(key(sessionId, seq)));
    }

    @Override
    public void save(AnswerFeedback f) {
        feedback.put(key(f.sessionId(), f.seq()), f);
    }

    @Override
    public List<AnswerFeedback> recent(
            String tenant, @Nullable String rating, Instant since, int limit) {
        return feedback.values().stream()
                .filter(f -> f.tenant().equals(tenant))
                .filter(f -> rating == null || f.rating().equals(rating))
                .filter(f -> !f.updatedAt().isBefore(since))
                .sorted(Comparator.comparing(AnswerFeedback::updatedAt).reversed())
                .limit(limit)
                .toList();
    }

    @Override
    public void purgeBefore(Instant time) {
        feedback.values().removeIf(f -> f.updatedAt().isBefore(time));
    }
}
