package io.aibi.app.jobs;

import io.aibi.freshness.FreshnessService;
import io.aibi.freshness.SyncService;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Probes datasets that are due for a freshness check, and runs due daily metadata syncs, once a
 * minute on one instance at a time.
 */
@Component
public class FreshnessJob {
  private final FreshnessService freshness;
  private final SyncService sync;

  public FreshnessJob(FreshnessService freshness, SyncService sync) {
    this.freshness = freshness;
    this.sync = sync;
  }

  @Scheduled(fixedDelayString = "${bi.platform.scheduler-tick:PT1M}")
  @SchedulerLock(name = "freshness-probe", lockAtMostFor = "PT10M")
  public void probe() {
    freshness.tick();
  }

  @Scheduled(fixedDelayString = "${bi.platform.scheduler-tick:PT1M}")
  @SchedulerLock(name = "datasource-sync", lockAtMostFor = "PT30M")
  public void sync() {
    sync.tick();
  }
}
