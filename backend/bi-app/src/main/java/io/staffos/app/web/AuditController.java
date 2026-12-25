package io.staffos.app.web;

import io.staffos.app.store.JdbcAuditSink;
import io.staffos.governance.audit.AuditRecord;
import io.staffos.governance.security.CurrentScope;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The tenant's audit trail, for stewards and admins. */
@RestController
@RequestMapping("/api/v1/audit")
public class AuditController {
    private final JdbcAuditSink audit;

    public AuditController(JdbcAuditSink audit) {
        this.audit = audit;
    }

    @GetMapping
    public List<AuditRecord> latest(@RequestParam(defaultValue = "100") int limit) {
        var scope = CurrentScope.get();
        Access.requireSteward(scope);
        return audit.latest(scope.tenant(), limit);
    }
}
