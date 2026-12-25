package io.staffos.app.eval.unfamiliar;

import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceStore;
import io.staffos.datasource.SyncSummary;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.TestResult;
import io.staffos.modeling.DatasetRecord;
import io.staffos.modeling.DatasetStore;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 评测用内存存储，每个业务库各自一份，互不可见。 */
final class MemoryStores {
    private MemoryStores() {}

    static final class Datasets implements DatasetStore {
        private final Map<String, DatasetRecord> records = new LinkedHashMap<>();

        @Override
        public List<DatasetRecord> list(String tenant) {
            return records.values().stream()
                    .filter(r -> "*".equals(tenant) || r.tenant().equals(tenant))
                    .sorted(Comparator.comparing(r -> r.draft().name()))
                    .toList();
        }

        @Override
        public Optional<DatasetRecord> find(String key) {
            return Optional.ofNullable(records.get(key));
        }

        @Override
        public void insert(DatasetRecord r) {
            records.put(r.key(), r);
        }

        @Override
        public boolean update(DatasetRecord r) {
            DatasetRecord old = records.get(r.key());
            if (old == null || old.version() != r.version()) {
                return false;
            }
            records.put(
                    r.key(),
                    new DatasetRecord(
                            r.key(),
                            r.tenant(),
                            r.draft(),
                            r.published(),
                            r.publishedVersion(),
                            r.publishedAt(),
                            r.publishedBy(),
                            r.status(),
                            r.lastError(),
                            r.createdBy(),
                            r.createdAt(),
                            r.updatedBy(),
                            r.updatedAt(),
                            r.version() + 1));
            return true;
        }

        @Override
        public void delete(String key) {
            records.remove(key);
        }
    }

    static final class Sources implements DataSourceStore {
        private final Map<String, DataSourceRecord> records = new LinkedHashMap<>();
        private final Map<String, List<TableMeta>> tables = new LinkedHashMap<>();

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
        public boolean update(DataSourceRecord r, long expected) {
            DataSourceRecord old = records.get(r.key());
            if (old == null || old.version() != expected) {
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
        public void replaceTables(String key, List<TableMeta> next, SyncSummary summary) {
            tables.put(key, List.copyOf(next));
            records.computeIfPresent(
                    key,
                    (k, r) ->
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
}
