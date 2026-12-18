package io.staffos.scheduler;

/** Produces a report for a schedule; the app wires it to the agent's skill runner. */
@FunctionalInterface
public interface ReportRunner {
  ReportOutcome run(ReportSchedule schedule);
}
