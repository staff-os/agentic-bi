package io.staffos.semantic.model;

import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/**
 * Maps a date range to one physical table inside a table family (for example, old vs. new
 * snapshot/mapping tables switched on a cutover date).
 *
 * @param targetTable physical table name in the data source
 * @param effectiveFrom inclusive start date, or null when open-ended in the past
 * @param effectiveTo inclusive end date, or null while current
 * @param label human-readable version label shown in lineage and SQL comments
 */
public record TimePartitionBinding(
        String targetTable,
        @Nullable LocalDate effectiveFrom,
        @Nullable LocalDate effectiveTo,
        @Nullable String label) {

    /** Returns true when this binding overlaps {@code [start, end]}. */
    public boolean overlaps(LocalDate start, LocalDate end) {
        if (effectiveFrom != null && end.isBefore(effectiveFrom)) {
            return false;
        }
        if (effectiveTo != null && start.isAfter(effectiveTo)) {
            return false;
        }
        return true;
    }
}
