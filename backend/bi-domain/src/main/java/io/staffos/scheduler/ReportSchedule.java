package io.staffos.scheduler;

import io.staffos.common.Scope;
import io.staffos.monitor.Channel;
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
 * @param recipients e-mail addresses
 * @param enabled paused schedules do not run
 * @param createdAt registration time; the first run is the first fire time after it
 * @param channels where the report goes; schedules stored before channels existed use e-mail
 * @param members users of the owner's tenant who get the enterprise messages and may open the full
 *     report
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
    Instant createdAt,
    List<Channel> channels,
    List<String> members) {
  public ReportSchedule withEnabled(boolean value) {
    return new ReportSchedule(
        id,
        name,
        owner,
        skill,
        cron,
        zone,
        variables,
        recipients,
        value,
        createdAt,
        channels,
        members);
  }

  public ReportSchedule {
    variables = io.staffos.common.Copies.map(variables);
    recipients = io.staffos.common.Copies.list(recipients);
    members = io.staffos.common.Copies.list(members);
    channels = channels == null ? List.of(Channel.EMAIL) : List.copyOf(channels);
  }
}
