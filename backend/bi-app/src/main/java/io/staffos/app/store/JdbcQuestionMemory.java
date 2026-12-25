package io.staffos.app.store;

import io.staffos.agent.memory.AnswerFeedback;
import io.staffos.agent.memory.AnswerFeedbackStore;
import io.staffos.agent.memory.SavedQuestion;
import io.staffos.agent.memory.SavedQuestionStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Saved questions and answer feedback in the saved_question and answer_feedback tables. */
@Component
public class JdbcQuestionMemory implements SavedQuestionStore, AnswerFeedbackStore {
    private static final String SAVED =
            "SELECT id, tenant, owner, question, created_at FROM saved_question";
    private static final String FEEDBACK =
            "SELECT session_id, seq, tenant, owner, question, standalone, understood, rating,"
                    + " reason, comment, created_at, updated_at FROM answer_feedback";
    private final JdbcClient jdbc;

    private final io.staffos.app.intelligence.GapLedger gaps;

    public JdbcQuestionMemory(JdbcClient jdbc, io.staffos.app.intelligence.GapLedger gaps) {
        this.gaps = gaps;
        this.jdbc = jdbc;
    }

    @Override
    public List<SavedQuestion> list(String tenant, String owner) {
        return jdbc.sql(SAVED + " WHERE tenant = ? AND owner = ? ORDER BY created_at DESC, id DESC")
                .params(tenant, owner)
                .query(JdbcQuestionMemory::saved)
                .list();
    }

    @Override
    public Optional<SavedQuestion> find(String tenant, String owner, String question) {
        return jdbc.sql(SAVED + " WHERE tenant = ? AND owner = ? AND question = ?")
                .params(tenant, owner, question)
                .query(JdbcQuestionMemory::saved)
                .optional();
    }

    @Override
    public void save(SavedQuestion q) {
        jdbc.sql(
                        "INSERT INTO saved_question (id, tenant, owner, question, created_at)"
                                + " VALUES (?, ?, ?, ?, ?)")
                .params(q.id(), q.tenant(), q.owner(), q.question(), Timestamp.from(q.createdAt()))
                .update();
    }

    @Override
    public boolean delete(String tenant, String owner, String id) {
        return jdbc.sql("DELETE FROM saved_question WHERE id = ? AND tenant = ? AND owner = ?")
                        .params(id, tenant, owner)
                        .update()
                > 0;
    }

    @Override
    public Optional<AnswerFeedback> find(String sessionId, long seq) {
        return jdbc.sql(FEEDBACK + " WHERE session_id = ? AND seq = ?")
                .params(sessionId, seq)
                .query(JdbcQuestionMemory::feedback)
                .optional();
    }

    @Override
    @Transactional
    public void save(AnswerFeedback f) {
        jdbc.sql("DELETE FROM answer_feedback WHERE session_id = ? AND seq = ?")
                .params(f.sessionId(), f.seq())
                .update();
        jdbc.sql(
                        "INSERT INTO answer_feedback (session_id, seq, tenant, owner, question,"
                                + " standalone, understood, rating, reason, comment, created_at,"
                                + " updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        f.sessionId(),
                        f.seq(),
                        f.tenant(),
                        f.owner(),
                        f.question(),
                        f.standalone(),
                        f.understood(),
                        f.rating(),
                        f.reason(),
                        f.comment(),
                        Timestamp.from(f.createdAt()),
                        Timestamp.from(f.updatedAt()))
                .update();
        gaps.rated(f);
    }

    @Override
    public List<AnswerFeedback> recent(
            String tenant, @Nullable String rating, Instant since, int limit) {
        String where = rating == null ? "" : " AND rating = :rating";
        var spec =
                jdbc.sql(
                                FEEDBACK
                                        + " WHERE tenant = :tenant AND updated_at >= :since"
                                        + where
                                        + " ORDER BY updated_at DESC LIMIT :limit")
                        .param("tenant", tenant)
                        .param("since", Timestamp.from(since))
                        .param("limit", limit);
        if (rating != null) {
            spec = spec.param("rating", rating);
        }
        return spec.query(JdbcQuestionMemory::feedback).list();
    }

    @Override
    public void purgeBefore(Instant time) {
        jdbc.sql("DELETE FROM answer_feedback WHERE updated_at < ?")
                .param(Timestamp.from(time))
                .update();
    }

    private static SavedQuestion saved(ResultSet rs, int n) throws SQLException {
        return new SavedQuestion(
                rs.getString("id"),
                rs.getString("tenant"),
                rs.getString("owner"),
                rs.getString("question"),
                rs.getTimestamp("created_at").toInstant());
    }

    private static AnswerFeedback feedback(ResultSet rs, int n) throws SQLException {
        return new AnswerFeedback(
                rs.getString("session_id"),
                rs.getLong("seq"),
                rs.getString("tenant"),
                rs.getString("owner"),
                rs.getString("question"),
                rs.getString("standalone"),
                rs.getString("understood"),
                rs.getString("rating"),
                rs.getString("reason"),
                rs.getString("comment"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
