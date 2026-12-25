package io.staffos.scheduler;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** Queues a reviewed report for its recipients (mail, enterprise messages). */
@FunctionalInterface
public interface DeliveryChannel {
    /**
     * Queues a report on every channel of the schedule, or on none when it throws. For a member's own
     * report, the member's result is recorded together with the messages.
     *
     * @param schedule the schedule
     * @param member the only recipient, whose permissions the report was computed with; null when the
     *     report goes to everybody
     * @param outcome a report that passed review
     * @param firedAt the run; the same run is never queued twice for the same recipient
     * @return what was queued, for the run record
     */
    Receipt deliver(
            ReportSchedule schedule,
            @Nullable String member,
            ReportOutcome outcome,
            Instant firedAt);

    /**
     * What a run queued.
     *
     * @param reportId the stored full report, or null when it is not kept
     * @param summary what was queued per channel and who was left out, as it reads
     */
    record Receipt(@Nullable String reportId, String summary) {}
}
