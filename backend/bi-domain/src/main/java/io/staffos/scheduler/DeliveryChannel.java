package io.staffos.scheduler;

/** Sends a report to its recipients (mail, IM webhook, ...). */
@FunctionalInterface
public interface DeliveryChannel {
  void deliver(ReportSchedule schedule, ReportOutcome outcome);
}
