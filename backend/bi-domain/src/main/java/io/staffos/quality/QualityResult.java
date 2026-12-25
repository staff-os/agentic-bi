package io.staffos.quality;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What the latest check found. Holds counts only, never values of the data.
 *
 * @param checkedAt when it ran
 * @param day the day that was checked; null for the whole table
 * @param rows rows checked
 * @param findings one per check
 * @param failing ids of the checks that failed, kept over a check that could not be completed
 * @param error why it could not be completed; null when it was
 */
public record QualityResult(
        Instant checkedAt,
        @Nullable LocalDate day,
        long rows,
        List<Finding> findings,
        List<String> failing,
        @Nullable String error) {
    public QualityResult {
        findings = io.staffos.common.Copies.list(findings);
        failing = io.staffos.common.Copies.list(failing);
    }

    /** How a check ended. */
    public enum Outcome {
        PASS,
        FAIL,
        /** There was not enough data to tell. */
        UNKNOWN
    }

    /**
     * One check.
     *
     * @param id stable id: null:field, keys or rows
     * @param name what was checked
     * @param detail what was found, in words
     */
    public record Finding(String id, String name, Outcome outcome, String detail) {}
}
