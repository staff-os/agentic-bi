package io.staffos.app.web;

import io.staffos.app.intelligence.HintStore.Proposal;
import io.staffos.app.intelligence.LearningService;
import io.staffos.app.intelligence.LearningService.AcceptGap;
import io.staffos.app.intelligence.LearningService.CorrectionForm;
import io.staffos.app.intelligence.LearningService.CorrectionInput;
import io.staffos.app.intelligence.LearningService.Gaps;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 纠正由会话所有者显式提交，治理人员只看聚合证据和授权后的短语。 */
@RestController
@RequestMapping("/api/v1")
public class LearningController {
    private static final String CORRECTION = "/sessions/{id}/events/{seq}/correction";
    private final LearningService learning;

    public LearningController(LearningService learning) {
        this.learning = learning;
    }

    @GetMapping(CORRECTION)
    public CorrectionForm correctionForm(@PathVariable String id, @PathVariable long seq) {
        return learning.form(CurrentScope.get(), id, seq);
    }

    @PutMapping(CORRECTION)
    @Audited("learning.correct")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void submitCorrection(
            @PathVariable String id, @PathVariable long seq, @RequestBody CorrectionInput input) {
        learning.correct(CurrentScope.get(), id, seq, input);
    }

    @DeleteMapping(CORRECTION)
    @Audited("learning.withdraw")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void withdrawCorrection(@PathVariable String id, @PathVariable long seq) {
        learning.withdraw(CurrentScope.get(), id, seq);
    }

    @GetMapping("/semantic/knowledge-gaps")
    public Gaps knowledgeGaps() {
        return learning.gaps(CurrentScope.get());
    }

    @PostMapping("/semantic/knowledge-gaps/{gap}/adopt")
    @Audited("learning.adopt")
    public Proposal adoptGap(@PathVariable String gap, @RequestBody AcceptGap request) {
        return learning.accept(CurrentScope.get(), gap, request);
    }
}
