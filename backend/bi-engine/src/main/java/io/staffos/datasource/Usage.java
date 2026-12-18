package io.staffos.datasource;

/**
 * Something that reads from a data source.
 *
 * @param kind e.g. {@code dataset}
 * @param key its key
 * @param name its display name
 */
public record Usage(String kind, String key, String name) {}
