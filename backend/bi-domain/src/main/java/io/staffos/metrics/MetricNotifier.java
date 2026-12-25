package io.staffos.metrics;

import java.util.Collection;
import org.jspecify.annotations.Nullable;

/** Tells people about metric changes, in their inboxes. */
public interface MetricNotifier {
    /**
     * Sends one notice to each recipient.
     *
     * @param recipients who to tell
     * @param notice what happened
     */
    void notify(Collection<Recipient> recipients, Notice notice);

    /**
     * A person in a tenant.
     *
     * @param tenant tenant
     * @param user user id
     */
    record Recipient(String tenant, String user) {}

    /**
     * What happened to a metric.
     *
     * @param kind approved, rejected or rolled_back
     * @param metric metric key
     * @param metricName metric name
     * @param version the version concerned
     * @param before the definition it replaced, in plain words
     * @param after the definition now in effect (or proposed, for a rejection), in plain words
     * @param reason why it was changed
     * @param by who approved, rejected or rolled back
     * @param comment the reviewer's comment
     */
    record Notice(
            String kind,
            String metric,
            String metricName,
            String version,
            @Nullable String before,
            String after,
            String reason,
            String by,
            @Nullable String comment) {}
}
