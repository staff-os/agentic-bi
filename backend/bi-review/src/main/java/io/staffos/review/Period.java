package io.staffos.review;

import java.time.LocalDate;

/**
 * The dates a piece of evidence covers, both included.
 *
 * @param start first day
 * @param end last day
 */
public record Period(LocalDate start, LocalDate end) {
    @Override
    public String toString() {
        return start + " ~ " + end;
    }
}
