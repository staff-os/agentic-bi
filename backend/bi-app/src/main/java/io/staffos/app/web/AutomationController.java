package io.staffos.app.web;

import io.staffos.app.intelligence.AutomationAdmissions;
import io.staffos.app.intelligence.AutomationAdmissions.AdmissionChange;
import io.staffos.app.intelligence.AutomationAdmissions.AdmissionView;
import io.staffos.app.intelligence.AutomationAdmissions.Capability;
import io.staffos.app.intelligence.AutomationAdmissions.EvaluationDraft;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 自动化能力的启用条件和状态：所有人可以查看，只有租户管理员可以调整。 */
@RestController
@RequestMapping("/api/v1/automation")
public class AutomationController {
    private final AutomationAdmissions admissions;

    public AutomationController(AutomationAdmissions admissions) {
        this.admissions = admissions;
    }

    @GetMapping("/admissions")
    public AdmissionView automationAdmissions() {
        return admissions.view(CurrentScope.get());
    }

    @Audited("automation.admission")
    @PutMapping("/admissions/{capability}")
    public AdmissionView changeAutomationAdmission(
            @PathVariable Capability capability, @RequestBody AdmissionChange change) {
        return admissions.change(CurrentScope.get(), capability, change);
    }

    @Audited("automation.evaluation")
    @PostMapping("/evaluations")
    public AdmissionView recordAutomationEvaluation(@RequestBody EvaluationDraft draft) {
        return admissions.record(CurrentScope.get(), draft);
    }
}
