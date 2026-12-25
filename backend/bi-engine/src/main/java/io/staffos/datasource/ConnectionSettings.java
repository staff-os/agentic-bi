package io.staffos.datasource;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * How to reach a data source. The password is kept apart (encrypted) and never part of these
 * settings, so settings can be shown and logged.
 *
 * @param host host name or IP address (network types)
 * @param port TCP port; empty means the type's default
 * @param database database name (for H2: the in-memory database name)
 * @param schema schema inside the database (PostgreSQL, SQL Server); empty means the type's default
 * @param username account name
 * @param sslMode transport security
 * @param connectTimeoutSeconds how long to wait for a connection
 * @param maxPoolSize pool size for queries
 * @param params extra driver parameters from the type's allow-list
 */
public record ConnectionSettings(
        @Nullable String host,
        @Nullable Integer port,
        @Nullable String database,
        @Nullable String schema,
        @Nullable String username,
        @Nullable SslMode sslMode,
        @Nullable Integer connectTimeoutSeconds,
        @Nullable Integer maxPoolSize,
        Map<String, String> params) {

    public static final int DEFAULT_CONNECT_TIMEOUT = 10;
    public static final int DEFAULT_POOL_SIZE = 8;

    /** Transport security, mapped to each driver's own option. */
    public enum SslMode {
        DISABLED,
        PREFERRED,
        REQUIRED
    }

    public ConnectionSettings {
        params = params == null ? Map.of() : Map.copyOf(params);
        host = trim(host);
        database = trim(database);
        schema = trim(schema);
        username = username == null ? null : username.strip();
    }

    /** Connect timeout in seconds, defaulted. */
    public int timeoutSeconds() {
        Integer t = connectTimeoutSeconds;
        return t == null ? DEFAULT_CONNECT_TIMEOUT : t;
    }

    /** Pool size, defaulted. */
    public int poolSize() {
        Integer p = maxPoolSize;
        return p == null ? DEFAULT_POOL_SIZE : p;
    }

    /** The account name, empty when missing. */
    public String user() {
        String u = username;
        return u == null ? "" : u;
    }

    /** The host, empty when missing. */
    public String hostName() {
        String h = host;
        return h == null ? "" : h;
    }

    /** The same settings with defaults filled in for the type. */
    public ConnectionSettings withDefaults(DataSourceType type) {
        return new ConnectionSettings(
                host,
                port == null && type.needsHost() ? Integer.valueOf(type.defaultPort()) : port,
                database,
                schemaFor(type),
                username,
                sslMode == null && type.needsHost() ? type.sslModes().getFirst() : sslMode,
                connectTimeoutSeconds == null
                        ? Integer.valueOf(DEFAULT_CONNECT_TIMEOUT)
                        : connectTimeoutSeconds,
                maxPoolSize == null ? Integer.valueOf(DEFAULT_POOL_SIZE) : maxPoolSize,
                params);
    }

    /** Oracle keeps names in upper case, and an account's own schema has the account's name. */
    private @Nullable String schemaFor(DataSourceType type) {
        if (type.protocol() != DataSourceType.Protocol.ORACLE) {
            return schema == null ? type.defaultSchema() : schema;
        }
        String own = schema == null ? user() : schema;
        return own.isEmpty() ? null : own.toUpperCase(java.util.Locale.ROOT);
    }

    /** Host, port and database as one line for lists, e.g. {@code db.example.com:3306/sales}. */
    public String address(DataSourceType type) {
        if (!type.needsHost()) {
            return "mem:" + database;
        }
        String base = host + ":" + (port == null ? type.defaultPort() : port) + "/" + database;
        return schema == null || !type.supportsSchema() ? base : base + " · " + schema;
    }

    /** Changes that point the connection somewhere else, so tables must be read again. */
    public boolean sameTarget(ConnectionSettings other) {
        return java.util.Objects.equals(host, other.host)
                && java.util.Objects.equals(port, other.port)
                && java.util.Objects.equals(database, other.database)
                && java.util.Objects.equals(schema, other.schema)
                && java.util.Objects.equals(username, other.username);
    }

    /** The same account on the same server, so a password saved for one is meant for the other. */
    public boolean sameAccount(ConnectionSettings other) {
        return java.util.Objects.equals(host, other.host)
                && java.util.Objects.equals(port, other.port)
                && java.util.Objects.equals(username, other.username);
    }

    private static @Nullable String trim(@Nullable String s) {
        if (s == null) {
            return null;
        }
        String t = s.strip();
        return t.isEmpty() ? null : t;
    }
}
