package io.staffos.datasource.jdbc;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceType;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;

/**
 * Read-only connection pools of the data sources users created, by data source key. Pools start
 * empty and connect lazily, so an unreachable source never blocks startup. Each pool remembers what
 * it connects with; asking for a source whose saved connection has changed since, here or on
 * another node, replaces the pool, and the old one closes after its running queries finish.
 */
public final class ConnectionPools implements AutoCloseable {
    /**
     * What a pool connects with. The password is compared in its encrypted form, which changes every
     * time one is saved.
     *
     * @param type connector type
     * @param settings connection settings
     * @param secret the stored, encrypted password
     */
    public record Target(
            DataSourceType type, ConnectionSettings settings, @Nullable String secret) {}

    private record Entry(Target target, HikariDataSource pool) {}

    private final ConcurrentMap<String, Entry> pools = new ConcurrentHashMap<>();
    private final PoolRetirer retirer;
    private final VendorDrivers drivers;
    private final HostPolicy hosts;

    public ConnectionPools() {
        this(VendorDrivers.none());
    }

    /**
     * @param drivers drivers the deployment provides
     */
    public ConnectionPools(VendorDrivers drivers) {
        this(new PoolRetirer(), drivers, new HostPolicy(List.of(), true));
    }

    /**
     * @param drivers drivers the deployment provides
     * @param hosts host access policy enforced when opening pools
     */
    public ConnectionPools(VendorDrivers drivers, HostPolicy hosts) {
        this(new PoolRetirer(), drivers, hosts);
    }

    ConnectionPools(PoolRetirer retirer) {
        this(retirer, VendorDrivers.none(), new HostPolicy(List.of(), true));
    }

    private ConnectionPools(PoolRetirer retirer, VendorDrivers drivers, HostPolicy hosts) {
        this.retirer = retirer;
        this.drivers = drivers;
        this.hosts = hosts;
    }

    /**
     * The pool connecting with exactly {@code target}, created if needed.
     *
     * @param password reads the plain password; only called when a pool is created
     */
    public DataSource get(String key, Target target, Supplier<String> password) {
        AtomicReference<@Nullable Entry> replaced = new AtomicReference<>();
        Entry current =
                pools.compute(
                        key,
                        (k, old) -> {
                            if (old != null && old.target().equals(target)) {
                                return old;
                            }
                            Entry created = new Entry(target, open(k, target, password.get()));
                            replaced.set(old);
                            return created;
                        });
        Entry old = replaced.get();
        if (old != null) {
            retirer.retire(old.pool());
        }
        return current.pool();
    }

    public void remove(String key) {
        Entry old = pools.remove(key);
        if (old != null) {
            retirer.retire(old.pool());
        }
    }

    private HikariDataSource open(String key, Target target, String password) {
        ConnectionSettings s = target.settings();
        String host = s.host();
        if (target.type() != DataSourceType.H2 && host != null && !host.isBlank()) {
            try {
                if (!hosts.allows(host)) {
                    throw new BiException(
                            ErrorCode.INVALID_REQUEST, "数据源地址 " + host + " 被安全策略禁止连接");
                }
            } catch (UnknownHostException e) {
                throw new BiException(ErrorCode.INVALID_REQUEST, "无法解析数据源地址 " + host, e);
            }
        }
        HikariConfig c = new HikariConfig();
        c.setPoolName("ds-" + key);
        JdbcAdapter adapter = JdbcAdapter.of(target.type());
        if (target.type().needsDriver()) {
            c.setDataSource(new VendorDataSource(drivers, target.type(), s, password));
        } else {
            c.setJdbcUrl(adapter.url(s));
            c.setUsername(s.user());
            c.setPassword(password);
        }
        c.setReadOnly(true);
        c.setMaximumPoolSize(s.poolSize());
        c.setMinimumIdle(0);
        c.setIdleTimeout(Duration.ofMinutes(10).toMillis());
        c.setConnectionTimeout(Duration.ofSeconds(s.timeoutSeconds()).toMillis());
        c.setInitializationFailTimeout(-1);
        c.setConnectionInitSql(adapter.session().initSql(s));
        return new HikariDataSource(c);
    }

    @Override
    public void close() {
        pools.values().forEach(e -> e.pool().close());
        pools.clear();
        retirer.close();
    }
}
