package io.staffos.freshness;

import java.time.Instant;
import java.time.LocalTime;
import org.jspecify.annotations.Nullable;

/**
 * A data source's scheduled metadata sync.
 *
 * @param tenant owning tenant
 * @param dataSource data source key
 * @param enabled runs on its schedule
 * @param at time of day, in the business time zone
 * @param frequency how often it runs
 * @param lastRun when it last ran
 * @param lastResult what the last run found, or why it failed
 * @param lastOk whether the last run succeeded
 * @param updatedBy who set it last
 * @param updatedAt when; the first run is the first due time after this
 */
public record SyncSchedule(
        String tenant,
        String dataSource,
        boolean enabled,
        LocalTime at,
        SyncFrequency frequency,
        @Nullable Instant lastRun,
        @Nullable String lastResult,
        boolean lastOk,
        String updatedBy,
        Instant updatedAt) {

    SyncSchedule ran(Instant when, String result, boolean ok) {
        return new SyncSchedule(
                tenant, dataSource, enabled, at, frequency, when, result, ok, updatedBy, updatedAt);
    }
}
