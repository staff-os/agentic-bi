package io.staffos.monitor;

import io.staffos.dashboard.FilterState;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** What a subscription or an alert rule does; stored as JSON. */
public sealed interface MonitorSpec {

    List<String> recipients();

    Set<Channel> channels();

    Cadence cadence();

    /** Whether a scheduled send waits for its data. */
    Readiness readiness();

    /**
     * A dashboard digest on a schedule.
     *
     * @param dashboard dashboard id
     * @param widgets widget ids to include; empty means all
     * @param filters filter values applied (time and dimensions only)
     * @param cadence when it runs
     * @param recipients user ids
     * @param channels inbox and/or e-mail
     * @param skipEmpty send nothing to a recipient for whom no widget has data
     */
    record SubscriptionSpec(
            String dashboard,
            List<String> widgets,
            FilterState filters,
            Cadence cadence,
            List<String> recipients,
            Set<Channel> channels,
            boolean skipEmpty,
            Readiness readiness)
            implements MonitorSpec {
        public SubscriptionSpec {
            widgets = List.copyOf(widgets);
            recipients = recipients.stream().distinct().toList();
            channels = Set.copyOf(channels);
        }

        /** A subscription that does not wait for its data. */
        public SubscriptionSpec(
                String dashboard,
                List<String> widgets,
                FilterState filters,
                Cadence cadence,
                List<String> recipients,
                Set<Channel> channels,
                boolean skipEmpty) {
            this(
                    dashboard,
                    widgets,
                    filters,
                    cadence,
                    recipients,
                    channels,
                    skipEmpty,
                    Readiness.NONE);
        }
    }

    /**
     * A metric check per period.
     *
     * @param metric metric key
     * @param grain period checked
     * @param where dimension values the metric is limited to
     * @param splitBy dimension whose values are checked one by one, or null
     * @param conditions when it fires
     * @param time time of day the check runs
     * @param recipients user ids
     * @param channels inbox and/or e-mail
     * @param analyze whether a fired alert also says why, found with the recipient's permissions
     */
    record AlertSpec(
            String metric,
            Grain grain,
            Map<String, List<String>> where,
            @Nullable String splitBy,
            ConditionGroup conditions,
            LocalTime time,
            List<String> recipients,
            Set<Channel> channels,
            Readiness readiness,
            boolean analyze)
            implements MonitorSpec {
        public AlertSpec {
            where = io.staffos.common.Copies.map(where);
            recipients = recipients.stream().distinct().toList();
            channels = Set.copyOf(channels);
        }

        /** A rule that does not analyze what it finds. */
        public AlertSpec(
                String metric,
                Grain grain,
                Map<String, List<String>> where,
                @Nullable String splitBy,
                ConditionGroup conditions,
                LocalTime time,
                List<String> recipients,
                Set<Channel> channels,
                Readiness readiness) {
            this(
                    metric,
                    grain,
                    where,
                    splitBy,
                    conditions,
                    time,
                    recipients,
                    channels,
                    readiness,
                    false);
        }

        /** A rule with one condition. */
        public AlertSpec(
                String metric,
                Grain grain,
                Map<String, List<String>> where,
                @Nullable String splitBy,
                Condition condition,
                LocalTime time,
                List<String> recipients,
                Set<Channel> channels,
                Readiness readiness) {
            this(
                    metric,
                    grain,
                    where,
                    splitBy,
                    ConditionGroup.of(condition),
                    time,
                    recipients,
                    channels,
                    readiness);
        }

        /** A rule with one condition that does not wait for its data. */
        public AlertSpec(
                String metric,
                Grain grain,
                Map<String, List<String>> where,
                @Nullable String splitBy,
                Condition condition,
                LocalTime time,
                List<String> recipients,
                Set<Channel> channels) {
            this(
                    metric,
                    grain,
                    where,
                    splitBy,
                    condition,
                    time,
                    recipients,
                    channels,
                    Readiness.NONE);
        }

        @Override
        public Cadence cadence() {
            return grain.cadence(time);
        }
    }
}
