package io.staffos.scheduler;

import java.util.List;

/**
 * What a report run produced.
 *
 * @param passed the independent review passed
 * @param title report title
 * @param body report text; the first line is the conclusion, the claims follow
 * @param credibility review credibility
 * @param issues review issues when not passed
 */
public record ReportOutcome(
    boolean passed, String title, String body, String credibility, List<String> issues) {
  public ReportOutcome {
    issues = io.staffos.common.Copies.list(issues);
  }
}
