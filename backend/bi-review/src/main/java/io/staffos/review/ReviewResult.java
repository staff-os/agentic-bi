package io.staffos.review;

import java.util.List;

/**
 * Outcome of a review.
 *
 * @param verdict pass, insufficient evidence or fail
 * @param credibility high, medium or low
 * @param issues problems found, per claim
 * @param checkedFigures how many figures were checked against evidence
 */
public record ReviewResult(
        Verdict verdict, Credibility credibility, List<Issue> issues, int checkedFigures) {
    /** Verdicts. */
    public enum Verdict {
        PASS,
        INSUFFICIENT_EVIDENCE,
        FAIL
    }

    /** Credibility ratings. */
    public enum Credibility {
        HIGH,
        MEDIUM,
        LOW
    }

    /**
     * A problem with one claim.
     *
     * @param claim index of the claim
     * @param severity fail or insufficient
     * @param problem what is wrong
     */
    public record Issue(int claim, Verdict severity, String problem) {}

    public ReviewResult {
        issues = io.staffos.common.Copies.list(issues);
    }

    public boolean passed() {
        return verdict == Verdict.PASS;
    }
}
