package io.staffos.scheduler;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What a report run produced.
 *
 * @param passed the independent review passed
 * @param title report title
 * @param body report text; the first line is the conclusion, the claims follow
 * @param credibility review credibility
 * @param issues review issues when not passed
 * @param access fingerprint of the permissions the numbers were computed with; null for reports
 *     stored before it was kept
 */
public record ReportOutcome(
        boolean passed,
        String title,
        String body,
        String credibility,
        List<String> issues,
        @Nullable String access) {
    public ReportOutcome {
        issues = io.staffos.common.Copies.list(issues);
    }

    /** An outcome that does not say which permissions it was computed with. */
    public ReportOutcome(
            boolean passed, String title, String body, String credibility, List<String> issues) {
        this(passed, title, body, credibility, issues, null);
    }
}
