package io.staffos.app.web;

import io.staffos.app.intelligence.HintGovernance;
import io.staffos.app.intelligence.HintGovernance.DraftRequest;
import io.staffos.app.intelligence.HintGovernance.HintReviewRequest;
import io.staffos.app.intelligence.HintGovernance.RestoreRequest;
import io.staffos.app.intelligence.HintGovernance.Workspace;
import io.staffos.app.intelligence.HintRuntime;
import io.staffos.app.intelligence.HintStore.HintReplay;
import io.staffos.app.intelligence.HintStore.Proposal;
import io.staffos.app.intelligence.HintStore.Release;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 仅为租户管理员和数据管理员提供。审计参数只取提案或运行标识。 */
@RestController
@RequestMapping("/api/v1/semantic")
public class HintGovernanceController {
    private final HintGovernance governance;

    private final HintRuntime runtime;

    public HintGovernanceController(HintGovernance governance, HintRuntime runtime) {
        this.governance = governance;
        this.runtime = runtime;
    }

    @Audited("hint.mode")
    @PutMapping("/hint-mode")
    public HintRuntime.Setting changeHintMode(@RequestBody HintRuntime.Change request) {
        return runtime.update(CurrentScope.get(), request);
    }

    @Audited("hint.rollback")
    @PostMapping("/hint-mode/rollback")
    public HintRuntime.Setting rollbackHintMode(@RequestParam long revision) {
        return runtime.rollback(CurrentScope.get(), revision);
    }

    @GetMapping("/hint-proposals")
    public Workspace hintWorkspace() {
        return governance.workspace(CurrentScope.get());
    }

    @GetMapping("/hint-proposals/{id}")
    public Proposal hintProposal(@PathVariable String id) {
        return governance.detail(CurrentScope.get(), id);
    }

    @Audited("hint.create")
    @PostMapping("/hint-proposals")
    public Proposal createHint(@RequestBody DraftRequest request) {
        return governance.save(CurrentScope.get(), null, request);
    }

    @Audited("hint.edit")
    @PutMapping("/hint-proposals/{id}")
    public Proposal editHint(@PathVariable String id, @RequestBody DraftRequest request) {
        return governance.save(CurrentScope.get(), id, request);
    }

    @Audited("hint.evaluate")
    @PostMapping("/hint-proposals/{id}/evaluate")
    public HintReplay evaluateHint(@PathVariable String id, @RequestParam long generation) {
        return governance.evaluate(CurrentScope.get(), id, generation);
    }

    @GetMapping("/hint-runs/{id}")
    public HintReplay hintReplay(@PathVariable String id) {
        return governance.run(CurrentScope.get(), id);
    }

    @Audited("hint.publish")
    @PostMapping("/hint-proposals/{id}/publish")
    public Proposal publishHint(@PathVariable String id, @RequestBody HintReviewRequest request) {
        return governance.review(CurrentScope.get(), id, request, true);
    }

    @Audited("hint.reject")
    @PostMapping("/hint-proposals/{id}/reject")
    public Proposal rejectHint(@PathVariable String id, @RequestBody HintReviewRequest request) {
        return governance.review(CurrentScope.get(), id, request, false);
    }

    @GetMapping("/hint-releases/{version}")
    public Release hintRelease(@PathVariable long version) {
        return governance.version(CurrentScope.get(), version);
    }

    @Audited("hint.restore")
    @PostMapping("/hint-releases/{version}/restore")
    public Proposal restoreHint(@PathVariable long version, @RequestBody RestoreRequest request) {
        return governance.restore(CurrentScope.get(), version, request);
    }
}
