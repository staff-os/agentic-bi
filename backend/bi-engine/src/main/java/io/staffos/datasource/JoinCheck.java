package io.staffos.datasource;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Whether joining a lookup table to a base table is safe.
 *
 * @param completed false when a probe failed or timed out; then the other values are partial
 * @param lookupUnique the lookup table has at most one row per key, so the join cannot repeat base
 *     rows
 * @param duplicates up to five keys that occur more than once in the lookup table
 * @param sampledRows base rows looked at for the match rate
 * @param matchedRows of those, rows that found a lookup row
 * @param error why the check did not complete
 */
public record JoinCheck(
        boolean completed,
        boolean lookupUnique,
        List<String> duplicates,
        long sampledRows,
        long matchedRows,
        @Nullable String error,
        long nullRows) {

    public JoinCheck(
            boolean completed,
            boolean lookupUnique,
            List<String> duplicates,
            long sampledRows,
            long matchedRows,
            @Nullable String error) {
        this(completed, lookupUnique, duplicates, sampledRows, matchedRows, error, 0);
    }

    public JoinCheck {
        duplicates = List.copyOf(duplicates);
    }

    /** Share of sampled base rows that found a lookup row; 1 when the base table is empty. */
    public double matchRate() {
        return sampledRows == 0 ? 1.0 : (double) matchedRows / sampledRows;
    }
}
