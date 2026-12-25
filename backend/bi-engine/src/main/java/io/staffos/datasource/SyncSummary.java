package io.staffos.datasource;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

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
 * @param changedAt when a sync last found a difference; null when none has since the first sync
 * @param changes what that sync found, at most {@link #MAX_CHANGES} tables; kept by later syncs
 *     that find nothing, so a frequent schedule does not wipe it
 */
public record SyncSummary(
        Instant at,
        int tables,
        int columns,
        int added,
        int removed,
        int changed,
        boolean truncated,
        long millis,
        @Nullable Instant changedAt,
        List<TableChange> changes) {
    /** Most changed tables, and changed columns per table, that are kept. */
    public static final int MAX_CHANGES = 50;

    public SyncSummary {
        changes =
                changes == null
                        ? List.of()
                        : changes.stream()
                                .limit(MAX_CHANGES)
                                .map(c ->
                                        new TableChange(
                                                c.table(),
                                                c.kind(),
                                                c.columns().stream().limit(MAX_CHANGES).toList()))
                                .toList();
    }

    /** Without the change details, for lists. */
    public SyncSummary brief() {
        return new SyncSummary(
                at, tables, columns, added, removed, changed, truncated, millis, changedAt,
                List.of());
    }
}
