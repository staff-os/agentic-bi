package io.staffos.common;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Access-ordered map that drops its least recently used entry past a capacity. Not thread-safe;
 * callers synchronize.
 *
 * @param <K> key type
 * @param <V> value type
 */
public final class LruMap<K, V> extends LinkedHashMap<K, V> {
    private static final long serialVersionUID = 1L;
    private final int capacity;

    public LruMap(int capacity) {
        super(16, 0.75f, true);
        this.capacity = capacity;
    }

    @Override
    protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
        return size() > capacity;
    }
}
