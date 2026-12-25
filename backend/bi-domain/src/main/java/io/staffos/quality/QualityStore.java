package io.staffos.quality;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Quality rules and their latest results, by tenant and dataset. */
public interface QualityStore {
    /**
     * A stored rule.
     *
     * @param updatedBy who set it; told when a check fails
     * @param result the latest result; null until the first check after a change
     */
    record Entry(
            String tenant,
            String dataset,
            QualityRule rule,
            String updatedBy,
            Instant updatedAt,
            @Nullable QualityResult result) {}

    Optional<Entry> find(String tenant, String dataset);

    /** Enabled rules of every tenant. */
    List<Entry> enabled();

    List<Entry> list(String tenant);

    /** Replaces the rule and clears its result. */
    void save(Entry entry);

    /** Records a result, unless the rule changed since {@code entry} was read. */
    boolean finish(Entry entry, QualityResult result);
}
