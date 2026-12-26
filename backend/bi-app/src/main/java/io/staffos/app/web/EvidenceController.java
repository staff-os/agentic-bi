package io.staffos.app.web;

import io.staffos.app.intelligence.AnswerEvidence;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/evidence")
public class EvidenceController {
    private final AnswerEvidence evidence;

    public EvidenceController(AnswerEvidence evidence) {
        this.evidence = evidence;
    }

    public record RecheckRequest(String mode) {}

    @GetMapping("/{id}")
    @Audited("evidence.get")
    public AnswerEvidence.Basis evidence(@PathVariable String id) {
        return evidence.inspect(CurrentScope.get(), id);
    }

    @PostMapping("/{id}/recheck")
    @Audited("evidence.recheck")
    public AnswerEvidence.Rechecked recheck(
            @PathVariable String id, @RequestBody RecheckRequest request) {
        if (!"ORIGINAL_DATES".equals(request.mode())) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请指定按原日期重算");
        }
        var scope = CurrentScope.get();
        var checked = evidence.recheck(scope, id);
        return new AnswerEvidence.Rechecked(
                checked.basis(),
                Access.canSeeSql(scope)
                        ? checked.result()
                        : QueryController.masked(checked.result()));
    }
}
