package io.staffos.app.web;

import io.staffos.app.intelligence.DelayImpactService;
import io.staffos.common.Scope;
import io.staffos.freshness.FreshnessService;
import io.staffos.freshness.FreshnessService.DatasetFreshness;
import io.staffos.freshness.SyncFrequency;
import io.staffos.freshness.SyncService;
import io.staffos.freshness.SyncService.SyncRunView;
import io.staffos.freshness.SyncService.SyncScheduleView;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Data freshness of published datasets, the update notification for data pipelines, and metadata
 * sync of data sources. Reading is open to every signed-in user (the same dates show on every
 * answer); checking, notifying and scheduling need a data steward.
 */
@RestController
@RequestMapping("/api/v1")
public class FreshnessController {
    private final FreshnessService freshness;
    private final SyncService sync;
    private final DelayImpactService impact;

    public FreshnessController(
            FreshnessService freshness, SyncService sync, DelayImpactService impact) {
        this.freshness = freshness;
        this.sync = sync;
        this.impact = impact;
    }

    /**
     * A scheduled sync setting as sent.
     *
     * @param enabled run on the schedule
     * @param time time of day, HH:MM
     * @param frequency hourly, daily or weekly; daily when missing
     * @param everyHours hours between runs of an hourly schedule
     * @param weekday day of a weekly schedule, 1 (Monday) to 7
     */
    public record SyncScheduleRequest(
            boolean enabled,
            @Nullable String time,
            SyncFrequency.@Nullable Unit frequency,
            @Nullable Integer everyHours,
            @Nullable Integer weekday) {}

    @GetMapping("/freshness/datasets")
    public List<DatasetFreshness> listFreshness() {
        return freshness.list(CurrentScope.get().tenant());
    }

    @GetMapping("/freshness/datasets/{key}")
    public DatasetFreshness getFreshness(@PathVariable String key) {
        return freshness.get(CurrentScope.get().tenant(), key);
    }

    /** What the dataset's delay affects, as far as the caller may see. */
    @GetMapping("/freshness/datasets/{key}/impact")
    public DelayImpactService.DelayImpact getDelayImpact(@PathVariable String key) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return impact.of(scope, key);
    }

    /** Probes the dataset now. */
    @PostMapping("/freshness/datasets/{key}/check")
    @Audited("freshness.check")
    public DatasetFreshness checkFreshness(@PathVariable String key) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return freshness.check(scope.tenant(), key);
    }

    /**
     * Called by a data pipeline when it has loaded new data into the dataset's tables: probes now and
     * invalidates cached results, so answers, dashboards and waiting subscriptions pick it up.
     */
    @PostMapping("/freshness/datasets/{key}/updated")
    @Audited("freshness.updated")
    public DatasetFreshness notifyUpdated(@PathVariable String key) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return freshness.updated(scope.tenant(), key);
    }

    /** Starts reading the source's tables and columns again; the outcome is polled. */
    @PostMapping("/datasources/{key}/sync")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public SyncRunView syncDataSource(@PathVariable String key) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return sync.start(scope.tenant(), scope.userId(), key);
    }

    @GetMapping("/datasources/{key}/sync")
    public SyncRunView getSync(@PathVariable String key) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return sync.latest(scope.tenant(), key);
    }

    @GetMapping("/datasources/{key}/sync-schedule")
    public SyncScheduleView getSyncSchedule(@PathVariable String key) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return sync.schedule(scope.tenant(), key);
    }

    @PutMapping("/datasources/{key}/sync-schedule")
    @Audited("datasource.sync-schedule.update")
    public SyncScheduleView saveSyncSchedule(
            @PathVariable String key, @RequestBody SyncScheduleRequest request) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return sync.save(
                scope.tenant(),
                scope.userId(),
                key,
                request.enabled(),
                request.time(),
                SyncFrequency.of(request.frequency(), request.everyHours(), request.weekday()));
    }
}
