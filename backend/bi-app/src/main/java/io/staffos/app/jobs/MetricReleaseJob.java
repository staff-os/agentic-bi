package io.staffos.app.jobs;

import io.staffos.app.store.MetricGovernance;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class MetricReleaseJob {
    private final MetricGovernance service;

    public MetricReleaseJob(MetricGovernance service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${BI_METRIC_TICK:PT30S}")
    @SchedulerLock(name = "metric-release", lockAtMostFor = "PT2M", lockAtLeastFor = "PT5S")
    public void tick() {
        for (var id : service.due()) {
            try {
                service.activate(id);
            } catch (RuntimeException ex) {
                org.slf4j.LoggerFactory.getLogger(MetricReleaseJob.class)
                        .warn("口径 {} 生效失败，下一轮重试", id, ex);
            }
        }
    }
}
