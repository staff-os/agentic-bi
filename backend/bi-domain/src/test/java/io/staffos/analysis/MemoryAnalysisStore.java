package io.staffos.analysis;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

final class MemoryAnalysisStore implements AnalysisStore {
    final Map<String, AnalysisRecord> items = new LinkedHashMap<>();

    @Override
    public synchronized List<AnalysisRecord> list(String tenant) {
        return items.values().stream().filter(r -> r.tenant().equals(tenant)).toList();
    }

    @Override
    public synchronized List<AnalysisRecord> all() {
        return new ArrayList<>(items.values());
    }

    @Override
    public synchronized Optional<AnalysisRecord> get(String id) {
        return Optional.ofNullable(items.get(id));
    }

    @Override
    public synchronized void insert(AnalysisRecord r) {
        items.put(r.id(), r);
    }

    @Override
    public synchronized boolean update(AnalysisRecord r, Instant expected) {
        AnalysisRecord cur = items.get(r.id());
        if (cur == null || !cur.updatedAt().equals(expected)) {
            return false;
        }
        items.put(r.id(), r);
        return true;
    }

    @Override
    public synchronized void delete(String id) {
        items.remove(id);
    }
}
