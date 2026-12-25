package io.staffos.query.result;

import java.time.LocalDate;
import java.time.LocalDateTime;
import org.jspecify.annotations.Nullable;

/**
 * How current one dataset behind a result is.
 *
 * @param dataset dataset key
 * @param name dataset display name
 * @param latest latest date found in the dataset, if known
 * @param status FRESH, LATE, UNKNOWN or UNDECLARED
 * @param note why it is late or unknown, for the user; null when fresh or undeclared
 * @param latestAt latest hour found, for datasets that are updated hourly; null for the others
 */
public record DataFreshness(
        String dataset,
        String name,
        @Nullable LocalDate latest,
        String status,
        @Nullable String note,
        @Nullable LocalDateTime latestAt) {

    /** The data is behind its declared update time. */
    public boolean late() {
        return "LATE".equals(status);
    }
}
