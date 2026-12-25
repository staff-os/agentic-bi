package io.staffos.review;

import java.util.List;

/**
 * What the analysis hands to review and, if it passes, to the user.
 *
 * @param title report title
 * @param conclusion one-paragraph conclusion
 * @param claims statements, each with its figures
 * @param evidence tables the claims cite
 */
public record AnalysisReport(
        String title, String conclusion, List<Claim> claims, List<Evidence> evidence) {
    public AnalysisReport {
        claims = io.staffos.common.Copies.list(claims);
        evidence = io.staffos.common.Copies.list(evidence);
    }
}
