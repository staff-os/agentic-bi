package io.staffos.metrics;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * Which version is a metric's current caliber, as set by an approval or a rollback.
 *
 * @param metric metric key
 * @param caliberId current caliber
 * @param changedBy who set it
 * @param changedAt when
 * @param reason why, for a rollback
 */
public record DefaultPointer(
        String metric,
        String caliberId,
        String changedBy,
        Instant changedAt,
        @Nullable String reason) {}
