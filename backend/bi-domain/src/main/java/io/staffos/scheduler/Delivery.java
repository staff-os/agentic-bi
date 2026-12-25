package io.staffos.scheduler;

import io.staffos.common.Copies;
import io.staffos.scheduler.RecipientRun.State;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * One run of a schedule.
 *
 * @param scheduleId schedule
 * @param firedAt the cron fire time the run was for
 * @param status delivered, withheld (review did not pass), failed, or still running
 * @param detail what happened
 * @param reportId the full report everybody got; null when nothing was delivered, when each
 *     recipient has their own, and for runs recorded before reports were kept
 * @param recipients each recipient's result when reports are computed per recipient, else empty
 */
public record Delivery(
        String scheduleId,
        Instant firedAt,
        Status status,
        String detail,
        @Nullable String reportId,
        List<RecipientRun> recipients) {
    /** Run outcomes. */
    public enum Status {
        RUNNING,
        DELIVERED,
        WITHHELD,
        FAILED
    }

    public Delivery {
        recipients = Copies.list(recipients);
    }

    /** A run whose recipients all get the same report. */
    public Delivery(
            String scheduleId,
            Instant firedAt,
            Status status,
            String detail,
            @Nullable String reportId) {
        this(scheduleId, firedAt, status, detail, reportId, List.of());
    }

    /** Sums up a run that computes a report per recipient. */
    public static Delivery of(String scheduleId, Instant firedAt, List<RecipientRun> recipients) {
        String counts =
                Arrays.stream(State.values())
                        .filter(s -> count(recipients, s) > 0)
                        .map(s -> s.label() + " " + count(recipients, s))
                        .collect(Collectors.joining("、"));
        return new Delivery(
                scheduleId,
                firedAt,
                overall(recipients),
                "按收件人权限生成，共 " + recipients.size() + " 人：" + counts,
                null,
                recipients);
    }

    private static Status overall(List<RecipientRun> recipients) {
        if (count(recipients, State.PENDING) + count(recipients, State.RUNNING) > 0) {
            return Status.RUNNING;
        }
        if (count(recipients, State.DELIVERED) > 0) {
            return Status.DELIVERED;
        }
        return count(recipients, State.WITHHELD) > 0 ? Status.WITHHELD : Status.FAILED;
    }

    private static long count(List<RecipientRun> recipients, State state) {
        return recipients.stream().filter(r -> r.state() == state).count();
    }
}
