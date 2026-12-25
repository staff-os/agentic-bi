package io.staffos.app.jobs;

import io.staffos.app.store.AccessExpiry;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 定时提醒即将到期的临时权限，同一时刻只在一个实例上运行。 */
@Component
public class AccessExpiryJob {
    private final AccessExpiry expiry;

    public AccessExpiryJob(AccessExpiry expiry) {
        this.expiry = expiry;
    }

    @Scheduled(fixedDelayString = "${bi.platform.access-expiry-tick:PT10M}")
    @SchedulerLock(name = "access-expiry", lockAtMostFor = "PT5M")
    public void tick() {
        expiry.tick();
    }
}
