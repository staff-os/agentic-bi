package io.staffos.app.web;

import io.staffos.agent.QuestionService;
import io.staffos.agent.memory.AnswerFeedback;
import io.staffos.agent.memory.SavedQuestion;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Saved questions and feedback on answers. Everyone saves and rates in their own conversations;
 * data stewards and admins read the feedback of their tenant.
 */
@RestController
@RequestMapping("/api/v1")
public class QuestionController {
    private final QuestionService questions;

    public QuestionController(QuestionService questions) {
        this.questions = questions;
    }

    /**
     * What to save: the words, or an answer whose question is saved in words that need no context.
     *
     * @param question the question
     * @param sessionId the answer's conversation
     * @param seq the answer's event number
     */
    public record SaveRequest(
            @Nullable @Size(max = 200) String question,
            @Nullable @Size(max = 40) String sessionId,
            @Nullable Long seq) {}

    /**
     * A rating.
     *
     * @param rating up or down
     * @param reason metric, filter, time, number or other; down only
     * @param comment free text; down only
     */
    public record Rating(
            @NotBlank String rating,
            @Nullable String reason,
            @Nullable @Size(max = 500) String comment) {}

    @GetMapping("/questions/saved")
    public List<SavedQuestion> saved() {
        return questions.saved(CurrentScope.get());
    }

    @Audited("question.save")
    @PostMapping("/questions/saved")
    public SavedQuestion save(@RequestBody @Valid SaveRequest req) {
        Scope scope = CurrentScope.get();
        String sessionId = req.sessionId();
        Long seq = req.seq();
        if (sessionId != null && seq != null) {
            return questions.saveAnswer(scope, sessionId, seq);
        }
        String q = req.question();
        if (q == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请提供问题，或回答所在的会话与序号");
        }
        return questions.save(scope, q);
    }

    @Audited("question.unsave")
    @DeleteMapping("/questions/saved/{id}")
    public ResponseEntity<Void> delete(@PathVariable String id) {
        questions.delete(CurrentScope.get(), id);
        return ResponseEntity.noContent().build();
    }

    @Audited("question.feedback")
    @PutMapping("/sessions/{id}/answers/{seq}/feedback")
    public AnswerFeedback rate(
            @PathVariable String id, @PathVariable long seq, @RequestBody @Valid Rating r) {
        return questions.rate(CurrentScope.get(), id, seq, r.rating(), r.reason(), r.comment());
    }

    @GetMapping("/questions/feedback")
    public List<AnswerFeedback> feedback(
            @RequestParam(required = false) @Nullable String rating,
            @RequestParam(defaultValue = "30") int days) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return questions.feedback(scope, rating, days);
    }
}
