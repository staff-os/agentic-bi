package io.staffos.evolution;

import java.util.List;

/**
 * Verified queries re-run under the candidate caliber, next to their current results.
 *
 * @param caliber candidate caliber id
 * @param rows one row per verified query
 * @param maxAbsChange largest relative change of a query's metric total
 */
public record ReplayReport(String caliber, List<Row> rows, double maxAbsChange) {
    /**
     * One replayed query.
     *
     * @param verifiedQuery verified query id
     * @param question its question
     * @param before metric total under the current default
     * @param after metric total under the candidate
     * @param change relative change
     */
    public record Row(
            String verifiedQuery, String question, double before, double after, double change) {}

    public ReplayReport {
        rows = io.staffos.common.Copies.list(rows);
    }
}
