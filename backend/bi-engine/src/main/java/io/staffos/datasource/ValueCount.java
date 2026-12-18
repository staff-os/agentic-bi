package io.staffos.datasource;

/**
 * A distinct column value and how many rows hold it.
 *
 * @param value the value as text
 * @param rows number of rows
 */
public record ValueCount(String value, long rows) {}
