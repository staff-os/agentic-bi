package io.staffos.metrics;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A test run of a new caliber against the current one on recent data.
 *
 * @param weeks one row per complete week, oldest first
 * @param dimension the dimension last week was split by, if any
 * @param breakdown last week by {@code dimension}, largest difference first (for a new metric,
 *     highest value first), at most {@link Replayer#SPLIT_ROWS} values; each row is one value, and
 *     rows can share a label when the dimension is masked for {@code by}
 * @param coverage how much of the split {@code breakdown} shows; null without a split and on runs
 *     saved before this was recorded, which only compared preview rows
 * @param by whose permissions the numbers were computed with
 * @param at when it ran
 */
public record Replay(
        List<Compared> weeks,
        @Nullable String dimension,
        List<Compared> breakdown,
        @Nullable Coverage coverage,
        String by,
        Instant at) {

    public Replay {
        weeks = List.copyOf(weeks);
        breakdown = List.copyOf(breakdown);
    }

    /**
     * 按维度拆分时读到的取值。
     *
     * @param total 新旧口径合并后的取值个数，脱敏后名称相同的取值分别计数，结果被截断时只是已读到的个数
     * @param truncated 结果达到行数上限，可能还有取值没有读到
     */
    public record Coverage(int total, boolean truncated) {}

    /**
     * One compared value.
     *
     * @param label week start or dimension value
     * @param before value under the current caliber; null for a new metric or no data
     * @param after value under the new caliber
     * @param change after / before - 1, when both are known and before is not zero
     */
    public record Compared(
            String label,
            @Nullable Double before,
            @Nullable Double after,
            @Nullable Double change) {

        /** A row with its change worked out. */
        public static Compared of(String label, @Nullable Double before, @Nullable Double after) {
            Double change =
                    before == null || after == null || before == 0 ? null : after / before - 1;
            return new Compared(label, before, after, change);
        }
    }

    /** The largest absolute change over the weeks, or null when nothing compares. */
    public @Nullable Double maxChange() {
        Double out = null;
        for (Compared r : weeks) {
            Double c = r.change();
            if (c != null && (out == null || Math.abs(c) > Math.abs(out))) {
                out = c;
            }
        }
        return out;
    }
}
