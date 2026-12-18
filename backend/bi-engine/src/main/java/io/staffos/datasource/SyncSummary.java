package io.staffos.datasource;

import java.time.Instant;

/**
 * What a metadata sync found.
 *
 * @param at when it finished
 * @param tables tables and views read
 * @param columns columns read
 * @param added tables new since the previous sync
 * @param removed tables gone since the previous sync
 * @param changed tables whose columns changed
 * @param truncated the source has more tables than the sync limit
 * @param millis how long it took
 */
public record SyncSummary(
    Instant at,
    int tables,
    int columns,
    int added,
    int removed,
    int changed,
    boolean truncated,
    long millis) {}
