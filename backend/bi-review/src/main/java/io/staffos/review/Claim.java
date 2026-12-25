package io.staffos.review;

import java.util.List;

/**
 * One statement in a report.
 *
 * @param text the statement
 * @param kind fact (states numbers) or inference (explains them)
 * @param figures numbers it states
 * @param evidenceIds evidence it relies on beyond its figures
 */
public record Claim(String text, Kind kind, List<Figure> figures, List<String> evidenceIds) {
    /** Claim kinds. */
    public enum Kind {
        FACT,
        INFERENCE
    }

    public Claim {
        figures = io.staffos.common.Copies.list(figures);
        evidenceIds = io.staffos.common.Copies.list(evidenceIds);
    }
}
