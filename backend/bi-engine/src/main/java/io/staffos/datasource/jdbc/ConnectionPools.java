package io.staffos.datasource.jdbc;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceType;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import javax.sql.DataSource;

/**
 * Read-only connection pools of the data sources users created, by data source key. Pools start
 * empty and connect lazily, so an unreachable source never blocks startup; replacing a pool closes
 * the old one after the swap, so running queries finish on it.
 */
public final class ConnectionPools implements AutoCloseable {
  private final ConcurrentMap<String, HikariDataSource> pools = new ConcurrentHashMap<>();

  public void register(String key, DataSourceType type, ConnectionSettings s, String password) {
    HikariConfig c = new HikariConfig();
    c.setPoolName("ds-" + key);
    c.setJdbcUrl(JdbcUrls.url(type, s));
    c.setUsername(s.user());
    c.setPassword(password == null ? "" : password);
    c.setReadOnly(true);
    c.setMaximumPoolSize(s.poolSize());
    c.setMinimumIdle(0);
    c.setIdleTimeout(Duration.ofMinutes(10).toMillis());
    c.setConnectionTimeout(Duration.ofSeconds(s.timeoutSeconds()).toMillis());
    c.setInitializationFailTimeout(-1);
    HikariDataSource old = pools.put(key, new HikariDataSource(c));
    if (old != null) {
      old.close();
    }
  }

  public Optional<DataSource> get(String key) {
    return Optional.ofNullable(pools.get(key));
  }

  public void remove(String key) {
    HikariDataSource old = pools.remove(key);
    if (old != null) {
      old.close();
    }
  }

  @Override
  public void close() {
    pools.values().forEach(HikariDataSource::close);
    pools.clear();
  }
}
