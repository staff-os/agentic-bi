package io.staffos.semantic.model;

/**
 * A data source. Credentials are never part of the semantic model; they live in the secret store
 * and the connection pool configuration.
 *
 * @param key stable key
 * @param dialect h2, postgres or starrocks
 * @param description what it holds
 */
public record DataSource(String key, String dialect, String description) {}
