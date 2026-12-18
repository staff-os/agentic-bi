package io.staffos.freshness;

import java.time.Instant;
import java.time.LocalTime;
import org.jspecify.annotations.Nullable;

/**
 * A data source's daily metadata sync.
 *
 * @param tenant owning tenant
 * @param dataSource data source key
 * @param enabled runs every day
 * @param at time of day, in the business time zone
 * @param lastRun when it last ran
 * @param lastResult what the last run found, or why it failed
 * @param lastOk whether the last run succeeded
 * @param updatedBy who set it last
 * @param updatedAt when; the first run is the first time of day after this
 */
public record SyncSchedule(
    String tenant,
    String dataSource,
    boolean enabled,
    LocalTime at,
    @Nullable Instant lastRun,
    @Nullable String lastResult,
    boolean lastOk,
    String updatedBy,
    Instant updatedAt) {

  SyncSchedule ran(Instant when, String result, boolean ok) {
    return new SyncSchedule(
        tenant, dataSource, enabled, at, when, result, ok, updatedBy, updatedAt);
  }
}
