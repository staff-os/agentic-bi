package io.staffos.app.jobs;

import io.staffos.app.store.SnapshotRefresh;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 检查到期的外部快照，同一时刻只有一个实例执行。 */
@Component
public class SnapshotRefreshJob {
    private final SnapshotRefresh refresh;

    public SnapshotRefreshJob(SnapshotRefresh refresh) {
        this.refresh = refresh;
    }

    /** 固定频率任务在独立线程运行，外部服务响应慢时不会拖住告警等其他任务。未结束时由锁跳过下一轮。 */
    @Scheduled(fixedRateString = "${BI_SNAPSHOT_REFRESH_TICK:${bi.platform.scheduler-tick:PT1M}}")
    @SchedulerLock(name = "snapshot-refresh", lockAtMostFor = "PT30M")
    public void tick() {
        refresh.tick();
    }
}
