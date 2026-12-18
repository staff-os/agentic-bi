package io.staffos.scheduler;

import java.time.Instant;

/**
 * One run of a schedule.
 *
 * @param scheduleId schedule
 * @param firedAt the cron fire time the run was for
 * @param status delivered, withheld (review did not pass) or failed
 * @param detail what happened
 */
public record Delivery(String scheduleId, Instant firedAt, Status status, String detail) {
  /** Run outcomes. */
  public enum Status {
    DELIVERED,
    WITHHELD,
    FAILED
  }
}
