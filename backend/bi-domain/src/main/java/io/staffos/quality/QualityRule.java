package io.staffos.quality;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What a dataset's data is checked for.
 *
 * @param enabled checked on its own when new data arrives
 * @param nulls fields that should have a value, each with the share of rows that may miss one
 * @param keys fields that together identify a row; empty when not checked
 * @param rowChange how far a day's rows may be from the recent days, in percent; null when not
 *     checked
 */
public record QualityRule(
        boolean enabled, List<NullLimit> nulls, List<String> keys, @Nullable Integer rowChange) {
    public static final int MAX_FIELDS = 20;
    public static final int MAX_KEYS = 5;

    public static final QualityRule NONE = new QualityRule(false, List.of(), List.of(), null);

    public QualityRule {
        nulls = io.staffos.common.Copies.list(nulls);
        keys = io.staffos.common.Copies.list(keys);
    }

    /**
     * A field that should have a value.
     *
     * @param maxPercent share of rows that may miss it, 0 to 100
     */
    public record NullLimit(String field, int maxPercent) {}

    public boolean checksNothing() {
        return nulls.isEmpty() && keys.isEmpty() && rowChange == null;
    }
}
