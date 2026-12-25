package io.staffos.metrics;

import java.util.List;
import java.util.Optional;

/** Stored caliber changes, platform-made composite metrics and current-caliber pointers. */
public interface MetricChangeStore {
    List<CaliberChange> changes();

    default List<CaliberChange> changes(String metric) {
        return changes().stream().filter(c -> c.metric().equals(metric)).toList();
    }

    Optional<CaliberChange> change(String caliberId);

    void insert(CaliberChange change);

    /** Replaces a change if it has not changed since {@code expected}; false otherwise. */
    boolean update(CaliberChange change, java.time.Instant expected);

    boolean delete(String caliberId);

    List<CompositeDefinition> composites();

    default Optional<CompositeDefinition> composite(String key) {
        return composites().stream().filter(c -> c.key().equals(key)).findFirst();
    }

    void saveComposite(CompositeDefinition definition);

    void deleteComposite(String key);

    List<DefaultPointer> pointers();

    void savePointer(DefaultPointer pointer);
}
