package io.staffos.datasource;

import org.jspecify.annotations.Nullable;

/**
 * How much a table holds and how recent it is.
 *
 * @param rows row count; null when it could not be counted in time
 * @param latest the last value of its time column; null when it has none
 */
public record TableSize(@Nullable Long rows, @Nullable String latest) {
  public static final TableSize UNKNOWN = new TableSize(null, null);
}
