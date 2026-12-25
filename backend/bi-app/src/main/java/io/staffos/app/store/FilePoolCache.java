package io.staffos.app.store;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.jdbc.PoolRetirer;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;

/** Per-token ReentrantLock-guarded LRU cache for file-backed H2 pools (virtual-thread safe). */
final class FilePoolCache {
    private record Loaded(HikariDataSource pool, long cells) {}

    private final int maxPools;
    private final long maxCells;
    private final LinkedHashMap<String, Loaded> cache = new LinkedHashMap<>(16, 0.75f, true);
    private final PoolRetirer retirer = new PoolRetirer();
    private final ReentrantLock cacheLock = new ReentrantLock();
    private final ConcurrentHashMap<String, ReentrantLock> buildLocks = new ConcurrentHashMap<>();

    FilePoolCache(int maxPools, long maxCells) {
        this.maxPools = maxPools;
        this.maxCells = maxCells;
    }

    DataSource getOrLoad(
            String token,
            long revision,
            Supplier<Long> cellCount,
            Consumer<HikariDataSource> loader) {
        String cacheKey = token + ":" + revision;
        DataSource hit = cached(cacheKey);
        if (hit != null) {
            return hit;
        }
        ReentrantLock tokenLock = buildLocks.computeIfAbsent(token, k -> new ReentrantLock());
        tokenLock.lock();
        try {
            hit = cached(cacheKey);
            if (hit != null) {
                return hit;
            }
            long cells = cellCount.get();
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl("jdbc:h2:mem:" + UUID.randomUUID() + ";DATABASE_TO_LOWER=TRUE");
            config.setMaximumPoolSize(4);
            config.setMinimumIdle(1);
            config.setMaxLifetime(0);
            HikariDataSource pool = new HikariDataSource(config);
            try {
                loader.accept(pool);
            } catch (RuntimeException ex) {
                pool.close();
                throw new BiException(ErrorCode.INVALID_REQUEST, "文件建表失败，请检查数据类型", ex);
            }
            cacheLock.lock();
            try {
                evictLocked(token);
                cache.put(cacheKey, new Loaded(pool, cells));
                while (cache.size() > 1
                        && (cache.size() > maxPools
                                || cache.values().stream().mapToLong(Loaded::cells).sum()
                                        > maxCells)) {
                    retirer.retire(cache.pollFirstEntry().getValue().pool());
                }
            } finally {
                cacheLock.unlock();
            }
            return pool;
        } finally {
            tokenLock.unlock();
        }
    }

    void evict(String token) {
        cacheLock.lock();
        try {
            evictLocked(token);
        } finally {
            cacheLock.unlock();
        }
        buildLocks.remove(token);
    }

    void close() {
        cacheLock.lock();
        try {
            cache.values().forEach(loaded -> loaded.pool().close());
            cache.clear();
        } finally {
            cacheLock.unlock();
        }
        buildLocks.clear();
        retirer.close();
    }

    private @Nullable DataSource cached(String cacheKey) {
        cacheLock.lock();
        try {
            Loaded loaded = cache.get(cacheKey);
            return loaded == null ? null : loaded.pool();
        } finally {
            cacheLock.unlock();
        }
    }

    private void evictLocked(String token) {
        cache.entrySet()
                .removeIf(entry -> {
                    if (!entry.getKey().startsWith(token + ":")) {
                        return false;
                    }
                    retirer.retire(entry.getValue().pool());
                    return true;
                });
    }
}
