package io.staffos.app.web;

import io.staffos.app.intelligence.GoalAssurance;
import io.staffos.app.intelligence.GoalProgressService;
import io.staffos.app.intelligence.GoalReferences;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/goals/references")
public class GoalReferenceController {
    private final GoalReferences goals;
    private final GoalAssurance assurance;

    public GoalReferenceController(GoalReferences goals, GoalAssurance assurance) {
        this.assurance = assurance;
        this.goals = goals;
    }

    @PostMapping
    @Audited("goal.reference.create")
    public GoalReferences.GoalLink createGoalReference(
            @RequestBody GoalProgressService.ProgressRequest request) {
        return goals.create(CurrentScope.get(), request);
    }

    @PostMapping("/{id}/progress")
    @Audited("goal.reference.read")
    public GoalReferences.GoalView readGoalReference(@PathVariable String id) {
        return goals.view(CurrentScope.get(), id);
    }

    @PostMapping("/assurance")
    @Audited("goal.assurance")
    public GoalAssurance.Proof attestGoal(@RequestBody GoalAssurance.Attestation request) {
        goals.requireEnabled();
        return assurance.attest(CurrentScope.get(), request);
    }
}
