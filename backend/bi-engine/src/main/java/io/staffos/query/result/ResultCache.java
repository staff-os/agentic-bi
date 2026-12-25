package io.staffos.query.result;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * Result cache keyed by query fingerprint, compiled SQL, caliber versions, permission fingerprint
 * and data version, so two users with different permissions never share an entry. It holds
 * previews; the full rows are in the {@link ResultStore}.
 */
public final class ResultCache {
    private record Entry(QueryResult result, Instant expires) {}

    private final Clock clock;
    private final Duration ttl;
    private final Map<String, Entry> entries;

    public ResultCache(Clock clock, Duration ttl, int capacity) {
        this.clock = clock;
        this.ttl = ttl;
        this.entries = new io.staffos.common.LruMap<>(capacity);
    }

    public synchronized Optional<QueryResult> get(String key) {
        Entry e = entries.get(key);
        if (e == null || e.expires().isBefore(clock.instant())) {
            entries.remove(key);
            return Optional.empty();
        }
        return Optional.of(e.result());
    }

    public synchronized void put(String key, QueryResult result) {
        entries.put(key, new Entry(result, clock.instant().plus(ttl)));
    }

    public synchronized int size() {
        return entries.size();
    }
}
