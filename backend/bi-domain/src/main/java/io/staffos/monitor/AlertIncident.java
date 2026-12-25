package io.staffos.monitor;

import java.time.Instant;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/**
 * One anomaly of a rule for one recipient, from the period it was first found to its recovery.
 * People have different permissions, so each follows their own.
 *
 * @param id id
 * @param tenant tenant
 * @param itemId the rule
 * @param user recipient
 * @param member split value, or null without a split
 * @param subject what is abnormal as it reads, e.g. {@code 华东 GMV}
 * @param status whether it still goes on
 * @param handling what the recipient does about it
 * @param note the recipient's note
 * @param started first day of the first period found
 * @param latest first day of the last period found
 * @param periods periods found so far
 * @param figure the last figure as it reads
 * @param recovered first day of the period that was normal again, or null
 * @param analyzed whether it has been analyzed automatically
 * @param createdAt when it was found
 * @param updatedAt last change
 */
public record AlertIncident(
        String id,
        String tenant,
        String itemId,
        String user,
        @Nullable String member,
        String subject,
        Status status,
        Handling handling,
        @Nullable String note,
        LocalDate started,
        LocalDate latest,
        int periods,
        String figure,
        @Nullable LocalDate recovered,
        boolean analyzed,
        Instant createdAt,
        Instant updatedAt) {

    /** Whether an anomaly goes on. */
    public enum Status {
        OPEN,
        RECOVERED,
        /** Nobody knows: the rule changed, or the person no longer receives it. */
        ENDED
    }

    /** What the recipient does about it. */
    public enum Handling {
        NEW,
        ACKNOWLEDGED,
        WORKING,
        /** No more messages about this anomaly, its recovery included. */
        CLOSED
    }

    /** Found again; a later period counts, the same period checked again does not. */
    AlertIncident again(LocalDate period, String newFigure, Instant at) {
        boolean later = period.isAfter(latest);
        return new AlertIncident(
                id,
                tenant,
                itemId,
                user,
                member,
                subject,
                status,
                handling,
                note,
                started,
                later ? period : latest,
                later ? periods + 1 : periods,
                newFigure,
                recovered,
                analyzed,
                createdAt,
                at);
    }

    AlertIncident finished(Status how, @Nullable LocalDate period, Instant at) {
        return new AlertIncident(
                id, tenant, itemId, user, member, subject, how, handling, note, started, latest,
                periods, figure, period, analyzed, createdAt, at);
    }

    AlertIncident handled(Handling how, @Nullable String text, Instant at) {
        return new AlertIncident(
                id, tenant, itemId, user, member, subject, status, how, text, started, latest,
                periods, figure, recovered, analyzed, createdAt, at);
    }

    AlertIncident withAnalysis() {
        return new AlertIncident(
                id, tenant, itemId, user, member, subject, status, handling, note, started, latest,
                periods, figure, recovered, true, createdAt, updatedAt);
    }
}
