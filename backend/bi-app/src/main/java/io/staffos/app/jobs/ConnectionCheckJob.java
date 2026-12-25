package io.staffos.app.jobs;

import io.staffos.app.store.ConnectionChecks;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 检查到期的数据源连接，同一时刻只有一个实例执行。 */
@Component
public class ConnectionCheckJob {
    private final ConnectionChecks checks;

    public ConnectionCheckJob(ConnectionChecks checks) {
        this.checks = checks;
    }

    /** 固定频率任务在独立线程运行，连接超时不会拖住告警等其他任务。 */
    @Scheduled(fixedRateString = "${bi.platform.scheduler-tick:PT1M}")
    @SchedulerLock(name = "datasource-check", lockAtMostFor = "PT30M")
    public void tick() {
        checks.tick();
    }
}
