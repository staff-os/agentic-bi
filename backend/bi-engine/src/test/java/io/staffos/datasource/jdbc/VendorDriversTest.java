package io.staffos.datasource.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.ConnectionSettings.SslMode;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.ErrorKind;
import io.staffos.datasource.TestResult;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Loads a stand-in for Oracle's driver from a jar, the way a deployment provides the real one. */
class VendorDriversTest {
    /** Notes what it is asked in system properties, which both class loaders see. */
    private static final String DRIVER =
            """
            package oracle.jdbc;

            import java.lang.reflect.Proxy;
            import java.sql.*;
            import java.util.Properties;
            import java.util.logging.Logger;

            public class OracleDriver implements Driver {
              public Connection connect(String url, Properties p) throws SQLException {
                System.setProperty("fake.oracle.url", url);
                System.setProperty("fake.oracle.encryption", p.getProperty("oracle.net.encryption_client"));
                if (!"secret".equals(p.getProperty("password"))) {
                  throw new SQLException("ORA-01017: invalid username/password", "72000", 1017,
                      new OracleDatabaseException());
                }
                return (Connection) proxy(Connection.class);
              }

              static Object proxy(Class<?> type) {
                return Proxy.newProxyInstance(OracleDriver.class.getClassLoader(), new Class<?>[] {type},
                    (self, m, a) -> {
                      switch (m.getName()) {
                        case "createStatement": return proxy(Statement.class);
                        case "getMetaData": return proxy(DatabaseMetaData.class);
                        case "getDatabaseProductName": return "Oracle";
                        case "getDatabaseProductVersion": return "19c";
                        case "isValid": return true;
                        case "execute":
                          System.setProperty("fake.oracle.sql", String.valueOf(a[0]));
                          if (String.valueOf(a[0]).contains("GONE")) {
                            throw new SQLException("ORA-01435: user does not exist", "42000", 1435,
                                new OracleDatabaseException());
                          }
                          return false;
                        case "hashCode": return System.identityHashCode(self);
                        case "equals": return self == a[0];
                        default:
                          Class<?> r = m.getReturnType();
                          return r == boolean.class ? (Object) false : r == int.class ? (Object) 0 : null;
                      }
                    });
              }

              public boolean acceptsURL(String url) { return true; }
              public DriverPropertyInfo[] getPropertyInfo(String url, Properties p) { return null; }
              public int getMajorVersion() { return 1; }
              public int getMinorVersion() { return 0; }
              public boolean jdbcCompliant() { return false; }
              public Logger getParentLogger() { return null; }
            }

            class OracleDatabaseException extends Exception {}
            """;

    @TempDir Path root;

    private void install() throws Exception {
        Path src =
                Files.createDirectories(root.resolve("src/oracle/jdbc"))
                        .resolve("OracleDriver.java");
        Files.writeString(src, DRIVER, StandardCharsets.UTF_8);
        Path out = Files.createDirectories(root.resolve("classes"));
        int code =
                ToolProvider.getSystemJavaCompiler()
                        .run(
                                null,
                                null,
                                null,
                                "-encoding",
                                "UTF-8",
                                "-d",
                                out.toString(),
                                src.toString());
        assertThat(code).isZero();
        Path jar = Files.createDirectories(root.resolve("oracle")).resolve("ojdbc.jar");
        try (JarOutputStream zip = new JarOutputStream(Files.newOutputStream(jar));
                Stream<Path> files = Files.walk(out)) {
            for (Path p : files.filter(Files::isRegularFile).toList()) {
                zip.putNextEntry(new JarEntry(out.relativize(p).toString().replace('\\', '/')));
                zip.write(Files.readAllBytes(p));
                zip.closeEntry();
            }
        }
    }

    private static ConnectionSettings settings(String schema, SslMode ssl) {
        ConnectionSettings s =
                new ConnectionSettings(
                                "ora.internal",
                                null,
                                "pdb1.example.com",
                                schema,
                                "bi_reader",
                                ssl,
                                5,
                                2,
                                Map.of())
                        .withDefaults(DataSourceType.ORACLE);
        JdbcUrls.validate(DataSourceType.ORACLE, s);
        return s;
    }

    private static ConnectionTester tester(VendorDrivers drivers) {
        return new ConnectionTester(new HostPolicy(List.of(), true), Clock.systemUTC(), drivers);
    }

    @Test
    void aTypeWithoutItsDriverIsNotOffered() {
        VendorDrivers drivers = new VendorDrivers(root);
        assertThat(drivers.installed(DataSourceType.ORACLE)).isFalse();
        assertThat(VendorDrivers.none().installed(DataSourceType.ORACLE)).isFalse();
        assertThatThrownBy(() ->
                        drivers.connect(
                                DataSourceType.ORACLE, "jdbc:oracle:thin:@//h", new Properties()))
                .isInstanceOfSatisfying(
                        SQLException.class,
                        e -> assertThat(ErrorClassifier.classify(e)).isEqualTo(ErrorKind.DRIVER));
        try (ConnectionTester tester = tester(drivers)) {
            assertThat(tester.supports(DataSourceType.ORACLE)).isFalse();
            assertThat(tester.supports(DataSourceType.MYSQL)).isTrue();
            assertThat(tester.supports(DataSourceType.HIVE)).isFalse();
        }
    }

    @Test
    void aDriverAddedLaterIsUsedForPools() throws Exception {
        try (VendorDrivers drivers = new VendorDrivers(root);
                ConnectionPools pools = new ConnectionPools(drivers)) {
            assertThat(drivers.installed(DataSourceType.ORACLE)).isFalse();
            install();
            assertThat(drivers.installed(DataSourceType.ORACLE)).isTrue();
            var target =
                    new ConnectionPools.Target(
                            DataSourceType.ORACLE, settings("mart", SslMode.REQUIRED), "stored");
            try (Connection c = pools.get("ora", target, () -> "secret").getConnection()) {
                assertThat(c.getMetaData().getDatabaseProductName()).isEqualTo("Oracle");
            }
            assertThat(System.getProperty("fake.oracle.url"))
                    .isEqualTo("jdbc:oracle:thin:@//ora.internal:1521/pdb1.example.com");
            assertThat(System.getProperty("fake.oracle.encryption")).isEqualTo("REQUIRED");
            assertThat(System.getProperty("fake.oracle.sql"))
                    .isEqualTo("ALTER SESSION SET CURRENT_SCHEMA = \"MART\"");
        }
    }

    @Test
    void aTestNamesWhatIsWrong() throws Exception {
        install();
        try (VendorDrivers drivers = new VendorDrivers(root);
                ConnectionPools ignored = new ConnectionPools(drivers)) {
            assertThat(drivers.installed(DataSourceType.ORACLE)).isTrue();
            ConnectionSettings local =
                    new ConnectionSettings(
                                    "127.0.0.1",
                                    1521,
                                    "pdb1",
                                    null,
                                    "bi_reader",
                                    null,
                                    5,
                                    2,
                                    Map.of())
                            .withDefaults(DataSourceType.ORACLE);
            try (ConnectionTester tester =
                    new ConnectionTester(
                            new HostPolicy(List.of(), true), Clock.systemUTC(), drivers)) {
                TestResult ok = tester.test(DataSourceType.ORACLE, local, "secret");
                assertThat(ok.ok()).isTrue();
                assertThat(ok.product()).isEqualTo("Oracle");
                assertThat(System.getProperty("fake.oracle.sql")).contains("\"BI_READER\"");
                assertThat(tester.test(DataSourceType.ORACLE, local, "wrong").kind())
                        .isEqualTo(ErrorKind.AUTH);
                ConnectionSettings gone =
                        new ConnectionSettings(
                                "127.0.0.1",
                                1521,
                                "pdb1",
                                "GONE",
                                "bi_reader",
                                SslMode.PREFERRED,
                                5,
                                2,
                                Map.of());
                TestResult missing = tester.test(DataSourceType.ORACLE, gone, "secret");
                assertThat(missing.kind()).isEqualTo(ErrorKind.DATABASE_NOT_FOUND);
                assertThat(missing.detail()).contains("Schema GONE 不存在");
            }
        }
    }
}
