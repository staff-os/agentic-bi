package io.staffos.review;

import java.util.List;

/**
 * What the analysis hands to review and, if it passes, to the user.
 *
 * @param title report title
 * @param conclusion one-paragraph conclusion
 * @param claims statements, each with its figures
 * @param evidence tables the claims cite
 * @param notes what readers of these figures have to know
 */
public record AnalysisReport(
    String title,
    String conclusion,
    List<Claim> claims,
    List<Evidence> evidence,
    List<String> notes) {
  public AnalysisReport {
    claims = io.staffos.common.Copies.list(claims);
    evidence = io.staffos.common.Copies.list(evidence);
    notes = io.staffos.common.Copies.list(notes);
  }
}
