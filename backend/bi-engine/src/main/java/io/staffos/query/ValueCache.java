package io.staffos.query;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** 维度取值的短期缓存。读取失败也会短暂记住，避免每次提问都等待同一个超时。 */
final class ValueCache {
    private static final int MAX_ENTRIES = 500;
    private static final long KEEP = TimeUnit.MINUTES.toNanos(10);
    private static final long RETRY = TimeUnit.MINUTES.toNanos(1);

    private record Entry(Optional<QueryService.DimensionValues> values, long until) {}

    private final Map<String, Entry> entries =
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
                    return size() > MAX_ENTRIES;
                }
            };

    Optional<QueryService.DimensionValues> get(
            String key, Supplier<Optional<QueryService.DimensionValues>> read) {
        long now = System.nanoTime();
        synchronized (entries) {
            Entry e = entries.get(key);
            if (e != null && e.until() - now > 0) {
                return e.values();
            }
        }
        // 读取在锁外进行，慢库不会拖住其他用户的提问。
        var values = read.get();
        synchronized (entries) {
            entries.put(key, new Entry(values, now + (values.isPresent() ? KEEP : RETRY)));
        }
        return values;
    }
}
