package io.staffos.metrics;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** An in-memory store for tests. */
final class MemoryChangeStore implements MetricChangeStore {
    final Map<String, CaliberChange> changes = new LinkedHashMap<>();
    final Map<String, CompositeDefinition> composites = new LinkedHashMap<>();
    final Map<String, DefaultPointer> pointers = new LinkedHashMap<>();

    @Override
    public List<CaliberChange> changes() {
        return new ArrayList<>(changes.values());
    }

    @Override
    public Optional<CaliberChange> change(String caliberId) {
        return Optional.ofNullable(changes.get(caliberId));
    }

    @Override
    public void insert(CaliberChange change) {
        changes.put(change.caliberId(), change);
    }

    @Override
    public boolean update(CaliberChange change, Instant expected) {
        CaliberChange cur = changes.get(change.caliberId());
        if (cur == null || !cur.updatedAt().equals(expected)) {
            return false;
        }
        changes.put(change.caliberId(), change);
        return true;
    }

    @Override
    public boolean delete(String caliberId) {
        return changes.remove(caliberId) != null;
    }

    @Override
    public List<CompositeDefinition> composites() {
        return new ArrayList<>(composites.values());
    }

    @Override
    public void saveComposite(CompositeDefinition definition) {
        composites.put(definition.key(), definition);
    }

    @Override
    public void deleteComposite(String key) {
        composites.remove(key);
    }

    @Override
    public List<DefaultPointer> pointers() {
        return new ArrayList<>(pointers.values());
    }

    @Override
    public void savePointer(DefaultPointer pointer) {
        pointers.put(pointer.metric(), pointer);
    }
}
