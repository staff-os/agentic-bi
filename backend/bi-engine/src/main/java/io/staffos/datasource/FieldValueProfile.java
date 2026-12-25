package io.staffos.datasource;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Sanitized value-domain profile for one physical column within a tenant and data source.
 *
 * <p>Sensitive or PII-like columns set {@code protectedColumn = true} and must never populate
 * {@code minValue}, {@code maxValue}, {@code topValues}, or {@code fallbackCodes}.
 */
public record FieldValueProfile(
        String tenant,
        String dataSource,
        String tableName,
        String columnName,
        String dataType,
        boolean protectedColumn,
        long sampledRows,
        long nullCount,
        long distinctCount,
        @Nullable String minValue,
        @Nullable String maxValue,
        List<ValueCount> topValues,
        List<ValueCount> fallbackCodes,
        Instant profiledAt) {

    public FieldValueProfile {
        topValues = protectedColumn || topValues == null ? List.of() : List.copyOf(topValues);
        fallbackCodes =
                protectedColumn || fallbackCodes == null ? List.of() : List.copyOf(fallbackCodes);
        minValue = protectedColumn ? null : minValue;
        maxValue = protectedColumn ? null : maxValue;
    }

    /** Null ratio in [0.0, 1.0]. */
    public double nullRatio() {
        return sampledRows <= 0 ? 0.0 : (double) nullCount / sampledRows;
    }
}
