package io.staffos.app.web;

import io.staffos.app.intelligence.GoalDirectory;
import io.staffos.app.intelligence.GoalPlans;
import io.staffos.app.intelligence.GoalProgressService;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/goals")
public class GoalController {
    private final GoalDirectory directory;
    private final GoalPlans plans;
    private final GoalProgressService progress;
    private final boolean enabled;
    private final boolean progressEnabled;

    public GoalController(
            GoalPlans plans,
            GoalDirectory directory,
            GoalProgressService progress,
            @Value("${bi.goals.enabled:false}") boolean enabled,
            @Value("${bi.goals.progress-enabled:false}") boolean progressEnabled) {
        this.plans = plans;
        this.directory = directory;
        this.progress = progress;
        this.enabled = enabled;
        this.progressEnabled = progressEnabled;
    }

    private Scope scope() {
        if (!enabled) {
            throw unavailable();
        }
        return CurrentScope.get();
    }

    private static BiException unavailable() {
        return new BiException(ErrorCode.NOT_FOUND, "经营目标不可用");
    }

    public record GoalCapabilities(boolean enabled, boolean progressEnabled, boolean canCreate) {}

    @GetMapping("/capabilities")
    public GoalCapabilities goalCapabilities() {
        Scope who = CurrentScope.get();
        return new GoalCapabilities(enabled, enabled && progressEnabled, enabled && who.isAdmin());
    }

    @GetMapping("/candidates")
    public List<GoalDirectory.GoalCandidate> goalCandidates() {
        return directory.candidates(scope());
    }

    @GetMapping("/visible")
    public List<GoalDirectory.VisibleGoal> visibleGoals() {
        return directory.visible(scope());
    }

    @GetMapping("/plans/{id}/history")
    @Audited("goal.history")
    public GoalDirectory.GoalHistory goalHistory(@PathVariable String id) {
        return directory.history(scope(), id);
    }

    @GetMapping("/plans/{id}/revisions/{rev}/amounts")
    @Audited("goal.amounts")
    public List<GoalDirectory.GoalAmount> goalAmounts(
            @PathVariable String id, @PathVariable long rev) {
        return directory.amounts(scope(), id, rev);
    }

    @GetMapping("/plans")
    public List<GoalPlans.Plan> goalPlans() {
        return plans.list(scope());
    }

    @PostMapping("/plans")
    @Audited("goal.create")
    @ResponseStatus(HttpStatus.CREATED)
    public GoalPlans.Plan createGoal(
            @RequestBody GoalPlans.Create request, @RequestHeader("Idempotency-Key") UUID key) {
        return plans.create(scope(), request, key.toString());
    }

    @PutMapping("/plans/{id}/grants")
    @Audited("goal.grant")
    public GoalPlans.Plan grantGoal(
            @PathVariable String id,
            @RequestBody GoalPlans.GrantChange change,
            @RequestHeader("Idempotency-Key") UUID key) {
        return plans.grant(scope(), id, change, key.toString());
    }

    @PostMapping(
            path = "/plans/{id}/imports/preview",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Audited("goal.preview")
    public GoalPlans.Preview previewGoal(
            @PathVariable String id,
            @RequestPart("lines") MultipartFile lines,
            @RequestPart(value = "curve", required = false) @Nullable MultipartFile curve) {
        return plans.preview(scope(), id, bytes(lines), curve == null ? null : bytes(curve));
    }

    @PostMapping(path = "/plans/{id}/revisions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Audited("goal.import")
    public GoalPlans.Revision importGoal(
            @PathVariable String id,
            @RequestPart("request") GoalPlans.DraftRequest request,
            @RequestPart("lines") MultipartFile lines,
            @RequestPart(value = "curve", required = false) @Nullable MultipartFile curve,
            @RequestHeader("Idempotency-Key") UUID key) {
        return plans.importDraft(
                scope(),
                id,
                request,
                bytes(lines),
                curve == null ? null : bytes(curve),
                key.toString());
    }

    @PostMapping("/plans/{id}/copies")
    @Audited("goal.copy")
    @ResponseStatus(HttpStatus.CREATED)
    public GoalPlans.Revision copyGoal(
            @PathVariable String id,
            @RequestBody GoalPlans.CopyRequest request,
            @RequestHeader("Idempotency-Key") UUID key) {
        return plans.copy(scope(), id, request, key.toString());
    }

    @GetMapping("/plans/{id}/revisions/{rev}")
    @Audited("goal.read")
    public GoalPlans.Revision readGoal(@PathVariable String id, @PathVariable long rev) {
        return plans.revision(scope(), id, rev);
    }

    @PostMapping("/plans/{id}/revisions/{rev}/{command}")
    @Audited("goal.transition")
    public GoalPlans.Revision transitionGoal(
            @PathVariable String id,
            @PathVariable long rev,
            @PathVariable String command,
            @RequestBody GoalPlans.Command request,
            @RequestHeader("Idempotency-Key") UUID key) {
        return plans.command(scope(), id, rev, command, request, key.toString());
    }

    @PostMapping("/resolve")
    @Audited("goal.resolve")
    public GoalPlans.GoalValue resolveGoal(@RequestBody GoalPlans.Resolve request) {
        return plans.resolve(scope(), request);
    }

    @PostMapping("/progress")
    @Audited("goal.progress")
    public GoalProgressService.ProgressResult goalProgress(
            @RequestBody GoalProgressService.ProgressRequest request) {
        if (!progressEnabled) {
            throw unavailable();
        }
        return progress.evaluate(scope(), request);
    }

    private static byte[] bytes(MultipartFile part) {
        if (part.isEmpty() || part.getSize() > 5L * 1024 * 1024) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请上传非空且不超过 5 MB 的 CSV");
        }
        try {
            return part.getBytes();
        } catch (IOException e) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "无法读取目标文件");
        }
    }
}
