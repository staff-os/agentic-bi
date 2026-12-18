package io.staffos.semantic.model;

/**
 * Row-level policy: rows are limited to the values of a user attribute on a dimension.
 *
 * @param dimension dimension key, e.g. {@code area}
 * @param attribute user attribute holding the allowed values, e.g. {@code area}
 */
public record RowPolicy(String dimension, String attribute) {}
