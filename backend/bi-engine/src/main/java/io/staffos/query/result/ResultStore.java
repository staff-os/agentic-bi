package io.staffos.query.result;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;

/**
 * Keeps full results for download and for evidence, owned by the user who ran the query. Bounded
 * LRU in memory with an optional shared backend for multi-instance deployments.
 */
public final class ResultStore {
    /** Soft cap on total rows retained in JVM heap across all cached results. */
    private static final int MAX_CACHED_ROWS = 200_000;

    /**
     * A stored result.
     *
     * @param owner user id
     * @param tenant tenant id
     * @param rows all rows
     * @param lineage provenance
     */
    public record Stored(
            String owner, String tenant, List<Map<String, Object>> rows, Lineage lineage) {}

    /** Optional durable/shared store backing cross-instance reads. */
    public interface Backend {
        void put(String id, Stored stored);

        Optional<Stored> find(String id);
    }

    private final Map<String, Stored> entries;
    private final @Nullable Backend backend;
    private final ReentrantLock lock = new ReentrantLock();
    private long cachedRows;

    public ResultStore(int capacity) {
        this(capacity, null);
    }

    public ResultStore(int capacity, @Nullable Backend backend) {
        this.entries = new io.staffos.common.LruMap<>(capacity);
        this.backend = backend;
    }

    public void put(String id, Stored stored) {
        cachePut(id, stored);
        if (backend != null) {
            backend.put(id, stored);
        }
    }

    /**
     * Makes a cached result readable by a user it is served to: the owner keeps the id, anyone else
     * gets an entry of their own over the same rows. The id is the same on every call, so repeated
     * cache hits do not push other results out. Only for results whose cache key proves that the user
     * may see the same rows; it is not an access check.
     *
     * @param id id of the cached result
     * @param scope the user the result is served to
     * @return the id this user reads the rows under, or empty when the rows are no longer kept
     */
    public Optional<String> share(String id, Scope scope) {
        Stored s = lookup(id);
        if (s == null || !s.tenant().equals(scope.tenant())) {
            return Optional.empty();
        }
        if (s.owner().equals(scope.userId())) {
            return Optional.of(id);
        }
        String own = "res_" + Hashing.shortSha256(id + "|" + scope.userId());
        put(own, new Stored(scope.userId(), scope.tenant(), s.rows(), s.lineage()));
        return Optional.of(own);
    }

    /** Returns the stored result if the caller owns it (or is an admin of the same tenant). */
    public Stored get(String id, Scope scope) {
        Stored s = lookup(id);
        if (s == null) {
            throw new BiException(
                    ErrorCode.NOT_FOUND, "Result " + id + " is gone or never existed");
        }
        boolean owner = s.owner().equals(scope.userId()) && s.tenant().equals(scope.tenant());
        if (!owner && !(scope.isAdmin() && s.tenant().equals(scope.tenant()))) {
            throw new BiException(
                    ErrorCode.PERMISSION_DENIED, "Result " + id + " belongs to another user");
        }
        return s;
    }

    private @Nullable Stored lookup(String id) {
        lock.lock();
        try {
            Stored hit = entries.get(id);
            if (hit != null) {
                return hit;
            }
        } finally {
            lock.unlock();
        }
        if (backend == null) {
            return null;
        }
        Optional<Stored> loaded = backend.find(id);
        loaded.ifPresent(s -> cachePut(id, s));
        return loaded.orElse(null);
    }

    private void cachePut(String id, Stored stored) {
        lock.lock();
        try {
            Stored prev = entries.put(id, stored);
            if (prev != null) {
                cachedRows -= prev.rows().size();
            }
            cachedRows += stored.rows().size();
            Iterator<Map.Entry<String, Stored>> it = entries.entrySet().iterator();
            while (cachedRows > MAX_CACHED_ROWS && entries.size() > 1 && it.hasNext()) {
                cachedRows -= it.next().getValue().rows().size();
                it.remove();
            }
        } finally {
            lock.unlock();
        }
    }
}
