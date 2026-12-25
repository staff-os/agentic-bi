package io.staffos.app.web;

import io.staffos.agent.VerifiedQuestionService;
import io.staffos.agent.VerifiedQuestionService.VerifiedDraft;
import io.staffos.agent.VerifiedQuestionService.VerifiedQuestion;
import io.staffos.agent.VerifiedQuestionService.VerifiedTrial;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Verified questions of the caller's tenant, for data stewards and admins: added from a down-rated
 * answer, checked again after a caliber change, disabled. The audit trail names the conversation or
 * the entry, never the words of the question.
 */
@RestController
@RequestMapping("/api/v1/questions")
public class VerifiedQuestionController {
    private final VerifiedQuestionService verified;

    public VerifiedQuestionController(VerifiedQuestionService verified) {
        this.verified = verified;
    }

    /**
     * A corrected question to try.
     *
     * @param question the question as it should have been asked
     */
    public record CorrectionRequest(@NotBlank @Size(max = 200) String question) {}

    /**
     * A checked trial to publish.
     *
     * @param question the corrected question
     * @param query the query the trial returned, unchanged
     * @param modelVersion the model version the trial returned
     * @param wordings corrected, original or both
     */
    public record PublishVerifiedRequest(
            @NotBlank @Size(max = 200) String question,
            @NotBlank @Size(max = 8000) String query,
            long modelVersion,
            @NotEmpty @Size(max = 2) List<@NotBlank String> wordings) {}

    /**
     * Confirms a reviewed entry.
     *
     * @param modelVersion the model version the review returned
     */
    public record ConfirmVerifiedRequest(long modelVersion) {}

    @GetMapping("/verified")
    public List<VerifiedQuestion> listVerified() {
        return verified.list(CurrentScope.get());
    }

    @Audited("question.verified.preview")
    @PostMapping("/feedback/{sessionId}/{seq}/verified/preview")
    public VerifiedTrial preview(
            @PathVariable String sessionId,
            @PathVariable long seq,
            @RequestBody @Valid CorrectionRequest req) {
        return verified.preview(CurrentScope.get(), sessionId, seq, req.question());
    }

    @Audited("question.verified.publish")
    @PostMapping("/feedback/{sessionId}/{seq}/verified")
    public List<VerifiedQuestion> publish(
            @PathVariable String sessionId,
            @PathVariable long seq,
            @RequestBody @Valid PublishVerifiedRequest req) {
        return verified.publish(
                CurrentScope.get(),
                sessionId,
                seq,
                new VerifiedDraft(req.question(), req.query(), req.modelVersion(), req.wordings()));
    }

    @Audited("question.verified.review")
    @PostMapping("/verified/{id}/review")
    public VerifiedTrial reviewVerified(@PathVariable String id) {
        return verified.review(CurrentScope.get(), id);
    }

    @Audited("question.verified.confirm")
    @PostMapping("/verified/{id}/confirm")
    public VerifiedQuestion confirmVerified(
            @PathVariable String id, @RequestBody @Valid ConfirmVerifiedRequest req) {
        return verified.confirm(CurrentScope.get(), id, req.modelVersion());
    }

    @Audited("question.verified.disable")
    @PostMapping("/verified/{id}/disable")
    public VerifiedQuestion disable(@PathVariable String id) {
        return verified.disable(CurrentScope.get(), id);
    }
}
