package io.staffos.app.web;

import io.staffos.app.diagnostics.DataHealth;
import io.staffos.app.diagnostics.DataHealth.DataHealthReport;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 当前管理员的资产诊断，不接受租户或用户参数。 */
@RestController
public class DataHealthController {
    private final DataHealth health;

    public DataHealthController(DataHealth health) {
        this.health = health;
    }

    @Audited(value = "diagnostics.data-health", async = true)
    @GetMapping("/api/v1/diagnostics/data-health")
    public DataHealthReport diagnosticDataHealth(@RequestParam(defaultValue = "24") int hours) {
        return health.report(CurrentScope.get(), hours);
    }
}
