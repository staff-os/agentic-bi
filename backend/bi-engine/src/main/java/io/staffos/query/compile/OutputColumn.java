package io.staffos.query.compile;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.jspecify.annotations.Nullable;

/**
 * Metadata of one result column.
 *
 * @param name column name in the result
 * @param role dimension, time, metric, derived or compare
 * @param ref semantic reference, e.g. {@code metric:gmv}
 * @param label display label
 * @param caliber caliber id for metric and compare columns
 * @param unit unit, e.g. CNY
 * @param format number, percent, currency
 * @param compare comparison name for compare columns
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OutputColumn(
        String name,
        String role,
        String ref,
        String label,
        @Nullable String caliber,
        @Nullable String unit,
        @Nullable String format,
        @Nullable String compare) {}
