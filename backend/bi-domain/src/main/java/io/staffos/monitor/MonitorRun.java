package io.staffos.monitor;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One run of a subscription or alert rule, with what happened for each recipient.
 *
 * @param id run id
 * @param itemId subscription or rule
 * @param firedAt the schedule time it ran for, or the click time of a manual run
 * @param manual started with 立即发送 / 立即检查
 * @param status overall outcome
 * @param summary one line for the run list
 * @param recipients per-recipient outcome
 * @param createdAt when it ran
 */
public record MonitorRun(
        String id,
        String itemId,
        Instant firedAt,
        boolean manual,
        Status status,
        String summary,
        List<RecipientResult> recipients,
        Instant createdAt) {

    public MonitorRun {
        recipients = List.copyOf(recipients);
    }

    /** Run outcomes. */
    public enum Status {
        /** Every recipient got the digest. */
        SENT,
        /** Nobody got anything and nothing failed (no data, no permission). */
        SKIPPED,
        /** Some recipients got it, some failed. */
        PARTIAL,
        /** It could not run, or every recipient failed. */
        FAILED,
        /** An alert fired for at least one recipient. */
        TRIGGERED,
        /** An alert ran and nothing crossed the condition. */
        QUIET
    }

    /**
     * What one recipient got.
     *
     * @param user user id
     * @param status sent, skipped, failed, triggered or quiet
     * @param note details, e.g. why it was skipped or which values fired
     */
    public record RecipientResult(String user, Status status, @Nullable String note) {}
}
