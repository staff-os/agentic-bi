package io.staffos.monitor;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A subscription or an alert rule as stored.
 *
 * @param id id
 * @param tenant tenant
 * @param owner creator's user id
 * @param name display name
 * @param spec what it does
 * @param enabled paused items do not run on schedule
 * @param pausedReason why it was paused automatically, or null
 * @param failures consecutive failed runs
 * @param lastFired the schedule time of the last scheduled run, or null
 * @param createdAt creation time
 * @param updatedAt last change
 * @param version optimistic lock
 */
public record MonitorItem(
        String id,
        String tenant,
        String owner,
        String name,
        MonitorSpec spec,
        boolean enabled,
        @Nullable String pausedReason,
        int failures,
        @Nullable Instant lastFired,
        Instant createdAt,
        Instant updatedAt,
        long version) {

    /** Item kinds. */
    public enum Kind {
        SUBSCRIPTION,
        ALERT
    }

    public Kind kind() {
        return spec instanceof MonitorSpec.AlertSpec ? Kind.ALERT : Kind.SUBSCRIPTION;
    }

    public MonitorItem withSpec(String newName, MonitorSpec newSpec, Instant at) {
        return new MonitorItem(
                id,
                tenant,
                owner,
                newName,
                newSpec,
                enabled,
                pausedReason,
                failures,
                lastFired,
                createdAt,
                at,
                version);
    }

    public MonitorItem withEnabled(boolean on, @Nullable String reason, Instant at) {
        return new MonitorItem(
                id,
                tenant,
                owner,
                name,
                spec,
                on,
                reason,
                on ? 0 : failures,
                lastFired,
                createdAt,
                at,
                version);
    }

    public MonitorItem withFired(Instant fired) {
        return new MonitorItem(
                id,
                tenant,
                owner,
                name,
                spec,
                enabled,
                pausedReason,
                failures,
                fired,
                createdAt,
                updatedAt,
                version);
    }

    public MonitorItem withFailures(int count) {
        return new MonitorItem(
                id,
                tenant,
                owner,
                name,
                spec,
                enabled,
                pausedReason,
                count,
                lastFired,
                createdAt,
                updatedAt,
                version);
    }
}
