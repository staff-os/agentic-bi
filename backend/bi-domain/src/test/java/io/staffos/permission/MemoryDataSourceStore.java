package io.staffos.permission;

import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceStore;
import io.staffos.datasource.SyncSummary;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.TestResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Test store with the same contract as the JDBC store. */
final class MemoryDataSourceStore implements DataSourceStore {
    final Map<String, DataSourceRecord> records = new LinkedHashMap<>();
    final Map<String, List<TableMeta>> tables = new LinkedHashMap<>();

    @Override
    public List<DataSourceRecord> list(String tenant) {
        return records.values().stream()
                .filter(r ->
                        r.tenant().equals(tenant)
                                || r.tenant().equals(DataSourceRecord.ALL_TENANTS))
                .toList();
    }

    @Override
    public Optional<DataSourceRecord> find(String key) {
        return Optional.ofNullable(records.get(key));
    }

    @Override
    public void insert(DataSourceRecord r) {
        records.put(r.key(), r);
    }

    @Override
    public boolean update(DataSourceRecord r, long expectedVersion) {
        DataSourceRecord old = records.get(r.key());
        if (old == null || old.version() != expectedVersion) {
            return false;
        }
        records.put(r.key(), r);
        return true;
    }

    @Override
    public void delete(String key) {
        records.remove(key);
        tables.remove(key);
    }

    @Override
    public void saveTest(String key, TestResult result) {
        records.computeIfPresent(key, (k, r) -> r.withTest(result));
    }

    @Override
    public void replaceTables(String key, List<TableMeta> t, SyncSummary summary) {
        tables.put(key, new ArrayList<>(t));
        DataSourceRecord r = records.get(key);
        records.put(
                key,
                new DataSourceRecord(
                        r.key(),
                        r.tenant(),
                        r.name(),
                        r.description(),
                        r.type(),
                        r.settings(),
                        r.secret(),
                        r.builtIn(),
                        r.status(),
                        r.lastTest(),
                        summary,
                        r.createdBy(),
                        r.createdAt(),
                        r.updatedBy(),
                        r.updatedAt(),
                        r.version()));
    }

    @Override
    public List<TableMeta> tables(String key) {
        return tables.getOrDefault(key, List.of());
    }

    @Override
    public Optional<TableMeta> table(String key, String schema, String name) {
        return tables(key).stream()
                .filter(t -> t.schema().equals(schema) && t.name().equals(name))
                .findFirst();
    }
}
