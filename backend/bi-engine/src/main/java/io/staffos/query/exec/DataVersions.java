package io.staffos.query.exec;

/**
 * A token per data source that changes when its data changes; part of result cache keys.
 * Implemented by the freshness module; without it the executor's hourly token applies.
 */
@FunctionalInterface
public interface DataVersions {

    String version(String dataSource);
}
