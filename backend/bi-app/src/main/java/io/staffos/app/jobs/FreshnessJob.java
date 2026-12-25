package io.staffos.app.jobs;

import io.staffos.freshness.FreshnessService;
import io.staffos.freshness.SyncService;
import io.staffos.quality.QualityService;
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
    private final QualityService quality;

    public FreshnessJob(FreshnessService freshness, SyncService sync, QualityService quality) {
        this.quality = quality;
        this.freshness = freshness;
        this.sync = sync;
    }

    @Scheduled(fixedDelayString = "${bi.platform.scheduler-tick:PT1M}")
    @SchedulerLock(name = "freshness-probe", lockAtMostFor = "PT10M")
    public void probe() {
        freshness.tick();
    }

    /** Follows the probe: a dataset is checked once a new complete day is there. */
    @Scheduled(fixedRateString = "${bi.platform.scheduler-tick:PT1M}")
    @SchedulerLock(name = "quality-check", lockAtMostFor = "PT30M")
    public void quality() {
        quality.tick();
    }

    /** At a fixed rate, which runs on its own thread: a slow source must not hold up other jobs. */
    @Scheduled(fixedRateString = "${bi.platform.scheduler-tick:PT1M}")
    @SchedulerLock(name = "datasource-sync", lockAtMostFor = "PT30M")
    public void sync() {
        sync.tick();
    }
}
