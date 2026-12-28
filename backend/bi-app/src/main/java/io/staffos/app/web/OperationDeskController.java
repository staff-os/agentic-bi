package io.staffos.app.web;

import io.staffos.app.diagnostics.OperationAnalytics;
import io.staffos.app.diagnostics.OperationDesk;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/diagnostics")
public class OperationDeskController {
    private final OperationDesk desk;

    public OperationDeskController(OperationDesk desk) {
        this.desk = desk;
    }

    @Audited(value = "diagnostics.releases", async = true)
    @GetMapping("/releases")
    public io.staffos.app.diagnostics.ReleaseComparison.ReleaseReport releaseComparison(
            @RequestParam(defaultValue = "24") int hours) {
        return desk.releases(CurrentScope.get(), hours);
    }

    @Audited(value = "diagnostics.overview", async = true)
    @GetMapping("/overview")
    public OperationAnalytics.OperationOverview operationOverview(
            @RequestParam(defaultValue = "24") int hours,
            @RequestParam(defaultValue = "ALL") OperationAnalytics.Filter filter,
            @RequestParam(defaultValue = "0") int page) {
        return desk.overview(CurrentScope.get(), hours, filter, page);
    }

    @Audited("diagnostics.followup")
    @PostMapping("/operations/{id}/followup")
    @org.springframework.web.bind.annotation.ResponseStatus(
            org.springframework.http.HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> recordOperationFollowup(
            @PathVariable UUID id, @RequestBody OperationDesk.OperationFollowup draft) {
        desk.record(CurrentScope.get(), id, draft);
        return ResponseEntity.noContent().build();
    }
}
