package io.staffos.datasource;

import java.util.List;
import java.util.Optional;

/** Persistence of data sources and their synced tables. */
public interface DataSourceStore {

    /** Sources a tenant sees: its own and the built-in ones. */
    List<DataSourceRecord> list(String tenant);

    Optional<DataSourceRecord> find(String key);

    void insert(DataSourceRecord r);

    /**
     * Replaces the definition if its version is still {@code expectedVersion}; the stored version
     * becomes {@code r.version()}.
     *
     * @return false when someone else changed it first
     */
    boolean update(DataSourceRecord r, long expectedVersion);

    void delete(String key);

    /** Records a connection test; does not touch the definition's version. */
    void saveTest(String key, TestResult result);

    /** Replaces the synced tables and records the sync. */
    void replaceTables(String key, List<TableMeta> tables, SyncSummary summary);

    List<TableMeta> tables(String key);

    Optional<TableMeta> table(String key, String schema, String name);
}
