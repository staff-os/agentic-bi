package io.staffos.app.jobs;

import io.staffos.freshness.FreshnessService;
import io.staffos.freshness.JoinKeys;
import io.staffos.freshness.SyncService;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Probes datasets that are due for a freshness check, checks that joined tables still have unique
 * keys, and runs due daily metadata syncs, once a minute on one instance at a time.
 */
@Component
public class FreshnessJob {
  private final FreshnessService freshness;
  private final SyncService sync;
  private final JoinKeys joinKeys;

  public FreshnessJob(FreshnessService freshness, SyncService sync, JoinKeys joinKeys) {
    this.freshness = freshness;
    this.joinKeys = joinKeys;
    this.sync = sync;
  }

  @Scheduled(fixedDelayString = "${bi.platform.scheduler-tick:PT1M}")
  @SchedulerLock(name = "freshness-probe", lockAtMostFor = "PT10M")
  public void probe() {
    freshness.tick();
  }

  @Scheduled(fixedDelayString = "${bi.platform.scheduler-tick:PT1M}")
  @SchedulerLock(name = "join-keys", lockAtMostFor = "PT30M")
  public void joinKeys() {
    joinKeys.tick();
  }

  @Scheduled(fixedDelayString = "${bi.platform.scheduler-tick:PT1M}")
  @SchedulerLock(name = "datasource-sync", lockAtMostFor = "PT30M")
  public void sync() {
    sync.tick();
  }
}
