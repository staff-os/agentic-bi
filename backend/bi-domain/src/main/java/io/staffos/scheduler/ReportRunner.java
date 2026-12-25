package io.staffos.scheduler;

import org.jspecify.annotations.Nullable;

/** Produces a report for a schedule; the app wires it to the agent's skill runner. */
@FunctionalInterface
public interface ReportRunner {
    /**
     * Computes one report.
     *
     * @param schedule the schedule
     * @param member the recipient whose current permissions the numbers are computed with, or null to
     *     compute them with the owner's
     * @throws ReportSkipped when this recipient cannot get a report now
     */
    ReportOutcome run(ReportSchedule schedule, @Nullable String member);
}
