package io.staffos.metrics;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A test run of a new caliber against the current one on recent data.
 *
 * @param weeks one row per complete week, oldest first
 * @param dimension the dimension last week was split by, if any
 * @param breakdown last week by {@code dimension}
 * @param by whose permissions the numbers were computed with
 * @param at when it ran
 */
public record Replay(
        List<Compared> weeks,
        @Nullable String dimension,
        List<Compared> breakdown,
        String by,
        Instant at) {

    public Replay {
        weeks = List.copyOf(weeks);
        breakdown = List.copyOf(breakdown);
    }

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
