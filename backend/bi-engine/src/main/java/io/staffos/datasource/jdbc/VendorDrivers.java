package io.staffos.datasource.jdbc;

import io.staffos.datasource.DataSourceType;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;

/**
 * JDBC drivers the platform does not ship, because their licence is for the deployment to accept.
 * Jars are put in a directory per type, e.g. {@code drivers/oracle/}. Each type gets a class loader
 * of its own, so a driver cannot replace the application's logging or network libraries.
 */
public final class VendorDrivers implements AutoCloseable {
    private static final Map<DataSourceType, String> CLASSES =
            Map.of(
                    DataSourceType.ORACLE, "oracle.jdbc.OracleDriver",
                    DataSourceType.SQLSERVER, "com.microsoft.sqlserver.jdbc.SQLServerDriver",
                    DataSourceType.HIVE, "org.apache.hive.jdbc.HiveDriver",
                    DataSourceType.MAXCOMPUTE, "com.aliyun.odps.jdbc.OdpsDriver");

    private final @Nullable Path root;
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<DataSourceType, URLClassLoader> loaders = new EnumMap<>(DataSourceType.class);

    /**
     * @param root directory holding one directory of jars per type; null when there is none
     */
    public VendorDrivers(@Nullable Path root) {
        this.root = root;
    }

    /** No drivers besides the ones on the class path. */
    public static VendorDrivers none() {
        return new VendorDrivers(null);
    }

    /** Whether the deployment provides a driver for the type. Looked up every time. */
    public boolean installed(DataSourceType type) {
        return !jars(type).isEmpty();
    }

    private List<Path> jars(DataSourceType type) {
        Path dir = root == null ? null : root.resolve(type.name().toLowerCase(Locale.ROOT));
        if (dir == null || !CLASSES.containsKey(type) || !Files.isDirectory(dir)) {
            return List.of();
        }
        try (var paths = Files.list(dir)) {
            return paths.filter(p -> p.toString().endsWith(".jar")).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private URLClassLoader loader(DataSourceType type) throws SQLException {
        lock.lock();
        try {
            URLClassLoader existing = loaders.get(type);
            if (existing == null) {
                existing = open(type);
                loaders.put(type, existing);
            }
            return existing;
        } finally {
            lock.unlock();
        }
    }

    private URLClassLoader open(DataSourceType type) throws SQLException {
        List<URL> urls = new ArrayList<>();
        try {
            for (Path p : jars(type)) {
                urls.add(p.toUri().toURL());
            }
        } catch (IOException e) {
            throw missing(type, e);
        }
        if (urls.isEmpty()) {
            throw missing(type, null);
        }
        return new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
    }

    /** Worded like the JDK's own message, which {@link ErrorClassifier} recognizes. */
    private static SQLException missing(DataSourceType type, @Nullable Throwable cause) {
        return new SQLException("No suitable driver: 未安装 " + type.label() + " 驱动或驱动不兼容", cause);
    }

    /** Opens a connection with the driver of the type. */
    public Connection connect(DataSourceType type, String url, Properties props)
            throws SQLException {
        URLClassLoader isolated = loader(type);
        Thread thread = Thread.currentThread();
        ClassLoader before = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(isolated);
            Driver driver =
                    isolated.loadClass(CLASSES.get(type))
                            .asSubclass(Driver.class)
                            .getConstructor()
                            .newInstance();
            Connection c = driver.connect(url, props);
            if (c == null) {
                throw new SQLException("连接地址无效");
            }
            return c;
        } catch (ReflectiveOperationException | LinkageError e) {
            throw missing(type, e);
        } finally {
            thread.setContextClassLoader(before);
        }
    }

    @Override
    public void close() {
        lock.lock();
        try {
            for (URLClassLoader l : loaders.values()) {
                try {
                    l.close();
                } catch (IOException e) {
                    // Only the jar files stay open until the process ends.
                    continue;
                }
            }
            loaders.clear();
        } finally {
            lock.unlock();
        }
    }
}
