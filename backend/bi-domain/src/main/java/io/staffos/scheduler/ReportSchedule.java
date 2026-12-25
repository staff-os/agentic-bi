package io.staffos.scheduler;

import io.staffos.common.Scope;
import io.staffos.monitor.Channel;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A scheduled report.
 *
 * @param id schedule id
 * @param name display name
 * @param owner the creator, whose permissions the run uses when the basis is {@link Basis#OWNER}
 * @param skill scenario skill to run
 * @param cron Spring cron expression (6 fields, seconds first)
 * @param zone time zone of the cron expression
 * @param variables plan variables
 * @param recipients e-mail addresses that get the owner's report
 * @param enabled paused schedules do not run
 * @param createdAt registration time; the first run is the first fire time after it
 * @param channels where the report goes; schedules stored before channels existed use e-mail
 * @param members users of the owner's tenant who get the report: each their own when the basis is
 *     {@link Basis#RECIPIENT}, else the enterprise messages about the owner's
 * @param basis whose permissions the numbers are computed with; schedules stored before this
 *     existed use the owner's
 * @param unapproved addresses outside the user directory that an administrator still has to
 *     approve; the schedule does not run until then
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
        List<String> members,
        @Nullable Basis basis,
        List<String> unapproved) {
    /** Whose permissions a report is computed with. */
    public enum Basis {
        /** The creator's: every recipient sees the creator's data. */
        OWNER,
        /** Each recipient's own. */
        RECIPIENT
    }

    public ReportSchedule {
        variables = io.staffos.common.Copies.map(variables);
        recipients = io.staffos.common.Copies.list(recipients);
        members = io.staffos.common.Copies.list(members);
        channels = channels == null ? List.of(Channel.EMAIL) : List.copyOf(channels);
        basis = basis == null ? Basis.OWNER : basis;
        unapproved = io.staffos.common.Copies.list(unapproved);
    }

    /** Whether each recipient gets a report computed with their own permissions. */
    public boolean perRecipient() {
        return basis == Basis.RECIPIENT;
    }

    /** Whether it waits for late data; schedules stored before this existed never wait. */
    public boolean holds() {
        return Boolean.TRUE.equals(variables.get("hold"));
    }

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
                members,
                basis,
                unapproved);
    }

    /** The schedule with every address approved. */
    public ReportSchedule approved() {
        return new ReportSchedule(
                id,
                name,
                owner,
                skill,
                cron,
                zone,
                variables,
                recipients,
                enabled,
                createdAt,
                channels,
                members,
                basis,
                List.of());
    }

    /** The schedule sending each of these users their own report, and nothing to plain addresses. */
    public ReportSchedule forEach(List<String> users) {
        return new ReportSchedule(
                id,
                name,
                owner,
                skill,
                cron,
                zone,
                variables,
                List.of(),
                enabled,
                createdAt,
                channels,
                users,
                Basis.RECIPIENT,
                List.of());
    }
}
