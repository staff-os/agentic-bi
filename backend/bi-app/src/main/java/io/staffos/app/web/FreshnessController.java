package io.staffos.app.web;

import io.staffos.common.Scope;
import io.staffos.freshness.FreshnessService;
import io.staffos.freshness.FreshnessService.DatasetFreshness;
import io.staffos.freshness.SyncService;
import io.staffos.freshness.SyncService.SyncScheduleView;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Data freshness of published datasets, the update notification for data pipelines, and daily
 * metadata sync of data sources. Reading is open to every signed-in user (the same dates show on
 * every answer); checking, notifying and scheduling need a data steward.
 */
@RestController
@RequestMapping("/api/v1")
public class FreshnessController {
  private final FreshnessService freshness;
  private final SyncService sync;

  public FreshnessController(FreshnessService freshness, SyncService sync) {
    this.freshness = freshness;
    this.sync = sync;
  }

  /**
   * A daily sync setting as sent.
   *
   * @param enabled run every day
   * @param time time of day, HH:MM
   */
  public record SyncScheduleRequest(boolean enabled, @Nullable String time) {}

  @GetMapping("/freshness/datasets")
  public List<DatasetFreshness> listFreshness() {
    return freshness.list();
  }

  @GetMapping("/freshness/datasets/{key}")
  public DatasetFreshness getFreshness(@PathVariable String key) {
    return freshness.get(key);
  }

  /** Probes the dataset now. */
  @PostMapping("/freshness/datasets/{key}/check")
  @Audited("freshness.check")
  public DatasetFreshness checkFreshness(@PathVariable String key) {
    Access.requireSteward(CurrentScope.get());
    return freshness.check(key);
  }

  /**
   * Called by a data pipeline when it has loaded new data into the dataset's tables: probes now and
   * invalidates cached results, so answers, dashboards and waiting subscriptions pick it up.
   */
  @PostMapping("/freshness/datasets/{key}/updated")
  @Audited("freshness.updated")
  public DatasetFreshness notifyUpdated(@PathVariable String key) {
    Access.requireSteward(CurrentScope.get());
    return freshness.updated(key);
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
    return sync.save(scope.tenant(), scope.userId(), key, request.enabled(), request.time());
  }
}
