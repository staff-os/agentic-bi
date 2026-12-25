package io.staffos.app.jobs;

import io.staffos.monitor.MonitorService;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Runs due subscriptions and alerts once a minute, on one instance at a time. */
@Component
public class MonitorJob {
    private final MonitorService service;

    public MonitorJob(MonitorService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${bi.platform.scheduler-tick:PT1M}")
    @SchedulerLock(name = "monitor-scheduler", lockAtMostFor = "PT10M")
    public void tick() {
        service.tick();
    }
}
