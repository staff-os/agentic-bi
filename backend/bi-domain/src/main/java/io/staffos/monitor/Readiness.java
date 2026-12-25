package io.staffos.monitor;

import java.util.Set;

/**
 * Whether a scheduled send waits for its data to be updated.
 *
 * @param hold hold the send while a dataset it reads is late
 * @param maxHours how long to hold at most, counted from the schedule time
 * @param onTimeout what to do when the data is still late after {@code maxHours}
 */
public record Readiness(boolean hold, int maxHours, OnTimeout onTimeout) {
    /** The hold limits offered. */
    public static final Set<Integer> HOURS = Set.of(1, 2, 4, 8);

    /** Items saved before readiness existed: they never wait. */
    public static final Readiness NONE = new Readiness(false, 4, OnTimeout.SEND);

    /** What the UI proposes for a new item. */
    public static final Readiness DEFAULT = new Readiness(true, 4, OnTimeout.SEND);

    /** What happens when the data is still late at the end of the hold. */
    public enum OnTimeout {
        /** Send anyway, with a note that the data may not be updated. */
        SEND,
        /** Skip this run. */
        SKIP
    }
}
