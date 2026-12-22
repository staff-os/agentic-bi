package io.staffos.scheduler;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One run of a schedule.
 *
 * @param scheduleId schedule
 * @param firedAt the cron fire time the run was for
 * @param status delivered, withheld (review did not pass) or failed
 * @param detail what happened
 * @param reportId the full report that was delivered; null when nothing was, and for runs recorded
 *     before reports were kept
 */
public record Delivery(
    String scheduleId, Instant firedAt, Status status, String detail, @Nullable String reportId) {
  /** Run outcomes. */
  public enum Status {
    DELIVERED,
    WITHHELD,
    FAILED
  }
}
