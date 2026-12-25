package io.staffos.review;

import java.util.Map;

/**
 * A number stated in a claim, with where to find it.
 *
 * @param label how the claim names it
 * @param value the stated value
 * @param evidenceId evidence table
 * @param rowMatch column values that identify the row; empty for single-row tables
 * @param column column holding the value
 */
public record Figure(
        String label,
        double value,
        String evidenceId,
        Map<String, Object> rowMatch,
        String column) {
    public Figure {
        rowMatch = io.staffos.common.Copies.map(rowMatch);
    }
}
