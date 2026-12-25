package io.staffos.app.jobs;

import io.staffos.scheduler.ReportScheduler;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Fires due report schedules once a minute, on one instance at a time. */
@Component
public class ReportJob {
    private final ReportScheduler scheduler;

    public ReportJob(ReportScheduler scheduler) {
        this.scheduler = scheduler;
    }

    @Scheduled(fixedDelayString = "${bi.platform.scheduler-tick:PT1M}")
    @SchedulerLock(name = "report-scheduler", lockAtMostFor = "PT10M")
    public void tick() {
        scheduler.tick();
    }
}
