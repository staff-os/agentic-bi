package io.staffos.evolution;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Verified queries re-run under the candidate caliber, next to their current results.
 *
 * @param caliber candidate caliber id
 * @param rows one row per verified query
 * @param maxAbsChange largest relative change of a query's metric total; queries without a
 *     relative change do not count
 * @param incomplete verified queries left out because their results exceed the row limit
 */
public record ReplayReport(
        String caliber, List<Row> rows, double maxAbsChange, List<String> incomplete) {
    /**
     * One replayed query.
     *
     * @param verifiedQuery verified query id
     * @param question its question
     * @param before metric total under the current default
     * @param after metric total under the candidate
     * @param change relative change, null when {@code before} is 0. Replays saved by older versions
     *     have 0 there.
     */
    public record Row(
            String verifiedQuery,
            String question,
            double before,
            double after,
            @Nullable Double change) {}

    public ReplayReport {
        rows = io.staffos.common.Copies.list(rows);
        // 升级前保存的回放没有这一项。
        incomplete = io.staffos.common.Copies.list(incomplete);
    }
}
