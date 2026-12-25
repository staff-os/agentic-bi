package io.staffos.app.web;

import io.staffos.app.intelligence.GraphSyncJob;
import io.staffos.app.intelligence.ImpactService;
import io.staffos.app.intelligence.LineageService;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.governance.security.CurrentScope;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ImpactController {
    private final ImpactService service;
    private final GraphSyncJob job;

    private final LineageService lineage;

    public ImpactController(ImpactService service, GraphSyncJob job, LineageService lineage) {
        this.lineage = lineage;
        this.service = service;
        this.job = job;
    }

    @PostMapping("/semantic/impact/preview")
    public ImpactService.ImpactPreview previewImpact(
            @RequestBody @Valid ImpactService.ImpactTarget target) {
        var scope = CurrentScope.get();
        Access.requireSteward(scope);
        return service.preview(scope, target);
    }

    @PostMapping("/semantic/impact/validate")
    public List<ImpactService.ImpactResult> validateImpact(
            @RequestBody @Valid ImpactService.ImpactValidation request) {
        var scope = CurrentScope.get();
        Access.requireSteward(scope);
        return service.validate(scope, request);
    }

    @GetMapping("/semantic/lineage/catalog")
    public List<LineageService.LineageEntry> lineageCatalog() {
        var scope = CurrentScope.get();
        Access.requireSteward(scope);
        return lineage.catalog(scope);
    }

    @PostMapping("/semantic/lineage")
    public LineageService.LineageResult traceLineage(
            @RequestBody @Valid LineageService.LineageTarget target) {
        var scope = CurrentScope.get();
        Access.requireSteward(scope);
        return lineage.trace(scope, target);
    }

    @GetMapping("/admin/graph/status")
    public GraphSyncJob.ImpactStatus graphStatus() {
        var scope = CurrentScope.get();
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅管理员可以查看同步状态");
        }
        return job.status(scope.tenant());
    }
}
