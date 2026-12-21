package io.staffos.app.store;

import io.staffos.app.config.EnterpriseProperties.Source;
import io.staffos.datasource.DataSourceType;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 按数据源类型隔离厂商驱动，防止独立驱动包覆盖应用的日志和网络依赖。 */
@Component
public class SnapshotDrivers {
  private final Path root;
  private final Map<DataSourceType, URLClassLoader> loaders = new EnumMap<>(DataSourceType.class);

  public SnapshotDrivers(@Value("${bi.enterprise.drivers:integrations/drivers}") String root) {
    this.root = Path.of(root);
  }

  private synchronized URLClassLoader loader(DataSourceType type) throws IOException {
    var existing = loaders.get(type);
    if (existing != null) {
      return existing;
    }
    var jars = new ArrayList<URL>();
    try (var paths = Files.list(root.resolve(type.name().toLowerCase(Locale.ROOT)))) {
      for (var path : paths.sorted().toList()) {
        if (path.toString().endsWith(".jar")) {
          jars.add(path.toUri().toURL());
        }
      }
    }
    var result = new URLClassLoader(jars.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
    loaders.put(type, result);
    return result;
  }

  @FunctionalInterface
  interface Work<T> {
    T run(Connection connection) throws SQLException;
  }

  <T> T read(Source s, Work<T> work) throws SQLException, IOException {
    String driver =
        switch (s.type()) {
          case ORACLE -> "oracle.jdbc.OracleDriver";
          case SQLSERVER -> "com.microsoft.sqlserver.jdbc.SQLServerDriver";
          case HIVE -> "org.apache.hive.jdbc.HiveDriver";
          case MAXCOMPUTE -> "com.aliyun.odps.jdbc.OdpsDriver";
          default -> throw new SQLException("不支持的 JDBC 驱动");
        };
    var thread = Thread.currentThread();
    var old = thread.getContextClassLoader();
    var isolated = loader(s.type());
    try {
      thread.setContextClassLoader(isolated);
      Driver instance =
          isolated.loadClass(driver).asSubclass(Driver.class).getConstructor().newInstance();
      var props = new Properties();
      if (s.username() != null) {
        props.setProperty("user", s.username());
      }
      if (s.password() != null) {
        props.setProperty("password", s.password());
      }
      try (var conn = instance.connect(s.url(), props)) {
        if (conn == null) {
          throw new SQLException("连接地址无效");
        }
        return work.run(conn);
      }
    } catch (ReflectiveOperationException | LinkageError ex) {
      throw new SQLException("驱动缺失或不兼容", ex);
    } finally {
      thread.setContextClassLoader(old);
    }
  }

  @PreDestroy
  public synchronized void close() throws IOException {
    for (var loader : loaders.values()) {
      loader.close();
    }
    loaders.clear();
  }
}
