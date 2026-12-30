package io.staffos.modeling;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Test store with the same contract as the JDBC store. */
final class MemoryDatasetStore implements DatasetStore {
    final Map<String, DatasetRecord> records = new LinkedHashMap<>();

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

    private final java.util.Set<String> planned = new java.util.HashSet<>();

    @Override
    public void insertPlanned(DatasetRecord r) {
        planned.add(r.key());
        insert(r);
    }

    @Override
    public boolean fromPlan(String key) {
        return planned.contains(key);
    }

    @Override
    public boolean update(DatasetRecord r) {
        DatasetRecord cur = records.get(r.key());
        if (cur == null || cur.version() != r.version()) {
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
        planned.remove(key);
    }
}
