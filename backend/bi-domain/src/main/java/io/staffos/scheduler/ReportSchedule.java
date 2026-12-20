package io.staffos.scheduler;

import io.staffos.common.Scope;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * A scheduled report. It runs with its owner's permissions, so recipients only ever get what the
 * owner can see.
 *
 * @param id schedule id
 * @param name display name
 * @param owner whose permissions the run uses
 * @param skill scenario skill to run
 * @param cron Spring cron expression (6 fields, seconds first)
 * @param zone time zone of the cron expression
 * @param variables plan variables
 * @param recipients delivery addresses
 * @param enabled paused schedules do not run
 * @param createdAt registration time; the first run is the first fire time after it
 */
public record ReportSchedule(
    String id,
    String name,
    Scope owner,
    String skill,
    String cron,
    String zone,
    Map<String, Object> variables,
    List<String> recipients,
    boolean enabled,
    Instant createdAt) {
  public ReportSchedule withEnabled(boolean value) {
    return new ReportSchedule(
        id, name, owner, skill, cron, zone, variables, recipients, value, createdAt);
  }

  public ReportSchedule {
    variables = io.staffos.common.Copies.map(variables);
    recipients = io.staffos.common.Copies.list(recipients);
  }
}
