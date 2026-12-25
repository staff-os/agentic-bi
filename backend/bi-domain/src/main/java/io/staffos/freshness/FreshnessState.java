package io.staffos.freshness;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * What the probes found for one published dataset.
 *
 * @param dataset dataset key
 * @param dataSource the dataset's data source
 * @param latest latest date in the base table at the last successful probe
 * @param checkedAt last successful probe
 * @param changedAt when {@code latest} last changed or an update was notified
 * @param notifiedAt last update notification
 * @param failures probes failed in a row
 * @param error why the last probe failed
 * @param attemptedAt last probe, successful or not
 * @param latestAt latest hour found, for datasets with an hourly rule; null for the others
 */
public record FreshnessState(
        String dataset,
        String dataSource,
        @Nullable LocalDate latest,
        @Nullable Instant checkedAt,
        @Nullable Instant changedAt,
        @Nullable Instant notifiedAt,
        int failures,
        @Nullable String error,
        @Nullable Instant attemptedAt,
        @Nullable LocalDateTime latestAt) {

    /** Probes failing in a row before the status turns unknown. */
    public static final int MAX_FAILURES = 3;

    public static FreshnessState initial(String dataset, String dataSource) {
        return new FreshnessState(dataset, dataSource, null, null, null, null, 0, null, null, null);
    }

    FreshnessState probed(@Nullable LocalDate found, @Nullable LocalDateTime hour, Instant at) {
        boolean changed = checkedAt == null || differs(found, hour);
        return new FreshnessState(
                dataset,
                dataSource,
                found,
                at,
                changed ? at : changedAt,
                notifiedAt,
                0,
                null,
                at,
                hour);
    }

    FreshnessState failed(String why, Instant at) {
        return new FreshnessState(
                dataset,
                dataSource,
                latest,
                checkedAt,
                changedAt,
                notifiedAt,
                failures + 1,
                why,
                at,
                latestAt);
    }

    FreshnessState notified(Instant at) {
        return new FreshnessState(
                dataset,
                dataSource,
                latest,
                checkedAt,
                at,
                at,
                failures,
                error,
                attemptedAt,
                latestAt);
    }

    boolean differs(@Nullable LocalDate found, @Nullable LocalDateTime hour) {
        return !Objects.equals(found, latest) || !Objects.equals(hour, latestAt);
    }

    /** No successful probe yet, or the last {@value #MAX_FAILURES} failed. */
    boolean unknown() {
        return checkedAt == null || failures >= MAX_FAILURES;
    }
}
