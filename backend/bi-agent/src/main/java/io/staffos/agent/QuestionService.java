package io.staffos.agent;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.memory.AnswerFeedback;
import io.staffos.agent.memory.AnswerFeedbackStore;
import io.staffos.agent.memory.SavedQuestion;
import io.staffos.agent.memory.SavedQuestionStore;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Saved questions and feedback on answers. A question is saved as words that stand on their own, so
 * it is answered afresh, with the asker's permissions, every time. Feedback is one per answer,
 * changeable, and kept for {@link #FEEDBACK_KEPT}.
 */
public final class QuestionService {
    /** Saved questions per user. */
    public static final int MAX_SAVED = 50;

    /** Longest saved question. */
    public static final int MAX_QUESTION = 200;

    /** Longest feedback comment. */
    public static final int MAX_COMMENT = 500;

    /** How long feedback is kept. */
    public static final Duration FEEDBACK_KEPT = Duration.ofDays(180);

    /** Reasons a down rating can give. */
    public static final Set<String> REASONS = Set.of("metric", "filter", "time", "number", "other");

    private final AgentService agent;
    private final SessionEventStore events;
    private final SavedQuestionStore saved;
    private final AnswerFeedbackStore feedback;
    private final Clock clock;

    public QuestionService(
            AgentService agent,
            SessionEventStore events,
            SavedQuestionStore saved,
            AnswerFeedbackStore feedback,
            Clock clock) {
        this.agent = agent;
        this.events = events;
        this.saved = saved;
        this.feedback = feedback;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ saved questions

    public List<SavedQuestion> saved(Scope scope) {
        return saved.list(scope.tenant(), scope.userId());
    }

    /** Saves a question; saving the same words again returns the saved one. */
    public SavedQuestion save(Scope scope, String question) {
        String q = question.strip();
        if (q.isEmpty() || q.length() > MAX_QUESTION) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "常用问题需为 1–" + MAX_QUESTION + " 字");
        }
        SavedQuestion existing = saved.find(scope.tenant(), scope.userId(), q).orElse(null);
        if (existing != null) {
            return existing;
        }
        if (saved.list(scope.tenant(), scope.userId()).size() >= MAX_SAVED) {
            throw new BiException(
                    ErrorCode.INVALID_REQUEST, "常用问题最多 " + MAX_SAVED + " 条，请先删除不再使用的问题");
        }
        SavedQuestion s =
                new SavedQuestion(
                        Ids.newId("sq"), scope.tenant(), scope.userId(), q, clock.instant());
        saved.save(s);
        return s;
    }

    /** Saves an answer's question in words that need no context. */
    public SavedQuestion saveAnswer(Scope scope, String sessionId, long seq) {
        return save(scope, standalone(answer(scope, sessionId, seq)));
    }

    public void delete(Scope scope, String id) {
        if (!saved.delete(scope.tenant(), scope.userId(), id)) {
            throw new BiException(ErrorCode.NOT_FOUND, "常用问题不存在");
        }
    }

    // ------------------------------------------------------------------ feedback

    /**
     * Rates an answer of the caller's own conversation; rating it again replaces the rating.
     *
     * @param rating up or down
     * @param reason one of {@link #REASONS}, down ratings only
     * @param comment free text, down ratings only
     */
    public AnswerFeedback rate(
            Scope scope,
            String sessionId,
            long seq,
            String rating,
            @Nullable String reason,
            @Nullable String comment) {
        if (!"up".equals(rating) && !"down".equals(rating)) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "评价只能是 up 或 down");
        }
        boolean down = "down".equals(rating);
        if (reason != null && (!down || !REASONS.contains(reason))) {
            throw new BiException(
                    ErrorCode.INVALID_REQUEST, "原因只能是 " + String.join(" / ", REASONS));
        }
        String text = comment == null || comment.isBlank() || !down ? null : comment.strip();
        if (text != null && text.length() > MAX_COMMENT) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "说明最多 " + MAX_COMMENT + " 字");
        }
        SessionEvent answer = answer(scope, sessionId, seq);
        Instant now = clock.instant();
        Instant first = feedback.find(sessionId, seq).map(AnswerFeedback::createdAt).orElse(now);
        AnswerFeedback f =
                new AnswerFeedback(
                        sessionId,
                        seq,
                        scope.tenant(),
                        scope.userId(),
                        askedBefore(sessionId, seq),
                        standalone(answer),
                        understood(answer),
                        rating,
                        down ? reason : null,
                        text,
                        first,
                        now);
        feedback.save(f);
        feedback.purgeBefore(now.minus(FEEDBACK_KEPT));
        return f;
    }

    /** Feedback in the caller's tenant over the last days; callers check who may read it. */
    public List<AnswerFeedback> feedback(Scope scope, @Nullable String rating, int days) {
        int span = Math.max(1, Math.min(days, (int) FEEDBACK_KEPT.toDays()));
        return feedback.recent(
                scope.tenant(), rating, clock.instant().minus(Duration.ofDays(span)), 200);
    }

    // ------------------------------------------------------------------ answers

    /** An answer event of the caller's own conversation. */
    private SessionEvent answer(Scope scope, String sessionId, long seq) {
        agent.session(sessionId, scope);
        for (SessionEvent e : events.after(sessionId, Math.max(0, seq - 1))) {
            if (e.seq() == seq && EventType.ANSWER.equals(e.type())) {
                return e;
            }
            if (e.seq() >= seq) {
                break;
            }
        }
        throw new BiException(ErrorCode.NOT_FOUND, "回答不存在");
    }

    private String askedBefore(String sessionId, long seq) {
        String asked = "";
        for (SessionEvent e : events.after(sessionId, 0)) {
            if (e.seq() >= seq) {
                break;
            }
            if (EventType.USER_MESSAGE.equals(e.type())
                    && e.payload().get("text") instanceof String t) {
                asked = t;
            }
        }
        return asked;
    }

    private static String standalone(SessionEvent answer) {
        Object s = answer.payload().get("standalone");
        if (s instanceof String text && !text.isBlank()) {
            return text;
        }
        throw new BiException(ErrorCode.INVALID_REQUEST, "这个回答没有可保存的问题");
    }

    private static String understood(SessionEvent answer) {
        Object u = answer.payload().get("understood");
        if (u instanceof List<?> l) {
            return String.join("；", l.stream().map(String::valueOf).toList());
        }
        return "";
    }
}
