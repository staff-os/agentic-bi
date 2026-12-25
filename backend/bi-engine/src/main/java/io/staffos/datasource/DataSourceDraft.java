package io.staffos.datasource;

import org.jspecify.annotations.Nullable;

/**
 * What a user submits to create, change or test a data source.
 *
 * @param key identifier for new sources; ignored on update
 * @param name display name
 * @param description optional description
 * @param type connector type
 * @param settings connection settings
 * @param password the password; empty on update keeps the stored one
 */
public record DataSourceDraft(
        @Nullable String key,
        @Nullable String name,
        @Nullable String description,
        @Nullable DataSourceType type,
        @Nullable ConnectionSettings settings,
        @Nullable String password) {}
