package io.staffos.app.jobs;

import io.staffos.governance.security.AttemptStore;
import io.staffos.governance.security.SecurityProperties;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Removes failed sign-in counts that no longer matter, once an hour on one instance. */
@Component
public class LoginAttemptJob {
    private final AttemptStore attempts;
    private final SecurityProperties props;

    public LoginAttemptJob(AttemptStore attempts, SecurityProperties props) {
        this.attempts = attempts;
        this.props = props;
    }

    @Scheduled(initialDelayString = "PT10M", fixedDelayString = "PT1H")
    @SchedulerLock(name = "login-attempt-purge", lockAtMostFor = "PT10M")
    public void purge() {
        attempts.purge(props.loginLimits().window());
    }
}
