package io.staffos.datasource.jdbc;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.ConnectionSettings.SslMode;
import io.staffos.datasource.DataSourceType;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Validates connection settings and builds JDBC URLs from them. Users never type a JDBC URL: every
 * part is checked against a strict format and extra parameters come from a per-type allow-list, so
 * a setting cannot smuggle driver options (MySQL's local-file loading and auto-deserialization are
 * forced off, H2's {@code INIT} scripts cannot be reached).
 */
public final class JdbcUrls {
    private static final Pattern HOST =
            Pattern.compile("^(?=.{1,253}$)[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?$");
    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9_$-]{1,64}$");

    /** Oracle service names usually carry a domain, e.g. {@code orclpdb1.example.com}. */
    private static final Pattern SERVICE =
            Pattern.compile("^[A-Za-z0-9_$](?:[A-Za-z0-9_$.-]{0,126}[A-Za-z0-9_$])?$");

    private static final Pattern PARAM_VALUE = Pattern.compile("^[A-Za-z0-9_./:+-]{0,128}$");
    private static final int MAX_USER = 128;
    private static final int MAX_TIMEOUT = 120;
    private static final int MAX_POOL = 50;

    private JdbcUrls() {}

    /**
     * Checks settings for a type; throws {@link ErrorCode#INVALID_REQUEST} naming the field.
     *
     * @param type the connector type
     * @param s settings with defaults applied
     */
    public static void validate(DataSourceType type, ConnectionSettings s) {
        validateAddress(type, s);
        validateAccount(s);
        Integer t = s.connectTimeoutSeconds();
        int timeout = t == null ? 0 : t;
        if (timeout < 1 || timeout > MAX_TIMEOUT) {
            throw invalid("connectTimeoutSeconds", "连接超时必须在 1 到 120 秒之间");
        }
        Integer p = s.maxPoolSize();
        int pool = p == null ? 0 : p;
        if (pool < 1 || pool > MAX_POOL) {
            throw invalid("maxPoolSize", "连接池大小必须在 1 到 50 之间");
        }
        validateParams(type, s.params());
    }

    private static void validateAddress(DataSourceType type, ConnectionSettings s) {
        if (type.needsHost()) {
            String host = s.host();
            if (host == null || !HOST.matcher(host).matches()) {
                throw invalid("host", "主机地址格式不正确：只能是域名或 IPv4 地址");
            }
            Integer port = s.port();
            if (port == null || port < 1 || port > 65_535) {
                throw invalid("port", "端口必须在 1 到 65535 之间");
            }
            if (s.sslMode() != null && !type.sslModes().contains(s.sslMode())) {
                throw invalid("sslMode", type.label() + " 只支持“必须加密”或“不加密”");
            }
        }
        JdbcAdapter.of(type).options().validateDatabase(s.database());
        String schema = s.schema();
        if (schema != null && !NAME.matcher(schema).matches()) {
            throw invalid("schema", "Schema 只能包含字母、数字、下划线、$ 和 -，最长 64 位");
        }
    }

    private static void validateAccount(ConnectionSettings s) {
        String user = s.user();
        if (user.isEmpty() || user.length() > MAX_USER) {
            throw invalid("username", "请填写用户名（最长 128 位）");
        }
        if (user.chars().anyMatch(Character::isISOControl)) {
            throw invalid("username", "用户名不能包含控制字符");
        }
    }

    private static void validateParams(DataSourceType type, Map<String, String> params) {
        for (Map.Entry<String, String> p : params.entrySet()) {
            if (!type.allowedParams().contains(p.getKey())) {
                throw invalid(
                        "params",
                        "不支持的连接参数 "
                                + p.getKey()
                                + "；可用参数："
                                + String.join("、", type.allowedParams()));
            }
            if (p.getValue() == null || !PARAM_VALUE.matcher(p.getValue()).matches()) {
                throw invalid("params", "连接参数 " + p.getKey() + " 的值格式不正确");
            }
        }
    }

    /** The JDBC URL for validated settings. */
    public static String url(DataSourceType type, ConnectionSettings s) {
        return JdbcAdapter.of(type).url(s);
    }

    /** 服务名格式与驱动属性由连接策略指定，账号和口令统一单独传递。 */
    enum Options {
        STANDARD {
            @Override
            void validateDatabase(@Nullable String database) {
                if (database == null || !NAME.matcher(database).matches()) {
                    throw invalid("database", "数据库名只能包含字母、数字、下划线、$ 和 -，最长 64 位");
                }
            }
        },
        ORACLE {
            @Override
            void validateDatabase(@Nullable String database) {
                if (database == null || !SERVICE.matcher(database).matches()) {
                    throw invalid("database", "服务名只能包含字母、数字、下划线、$、点和 -，最长 128 位");
                }
            }

            @Override
            void configure(Properties p, ConnectionSettings s) {
                // 只允许白名单内的自定义项，固定加密、超时和类型转换设置优先。
                p.putAll(s.params());
                p.putIfAbsent("defaultRowPrefetch", "200");
                String encryption = oracleEncryption(s.sslMode());
                p.setProperty("oracle.net.encryption_client", encryption);
                p.setProperty("oracle.net.crypto_checksum_client", encryption);
                p.setProperty(
                        "oracle.net.CONNECT_TIMEOUT", String.valueOf(s.timeoutSeconds() * 1000));
                p.setProperty("v$session.program", "bi-platform");
                p.setProperty("oracle.jdbc.J2EE13Compliant", "true");
                p.setProperty("fixedString", "true");
            }
        };

        abstract void validateDatabase(@Nullable String database);

        void configure(Properties p, ConnectionSettings s) {
            // 其余协议通过连接地址传递参数。
        }
    }

    /** What the driver takes beside the URL, the account included. */
    public static Properties properties(
            DataSourceType type, ConnectionSettings s, @Nullable String password) {
        Properties p = new Properties();
        JdbcAdapter.of(type).options().configure(p, s);
        p.setProperty("user", s.user());
        p.setProperty("password", password == null ? "" : password);
        return p;
    }

    /** Oracle's own network encryption, which needs no certificate on either side. */
    private static String oracleEncryption(@Nullable SslMode mode) {
        if (mode == null) {
            return "REQUESTED";
        }
        return switch (mode) {
            case DISABLED -> "REJECTED";
            case PREFERRED -> "REQUESTED";
            case REQUIRED -> "REQUIRED";
        };
    }

    static String mysql(ConnectionSettings s) {
        Map<String, String> q = new LinkedHashMap<>(s.params());
        // Forced last so nothing can switch them back on.
        SslMode ssl = s.sslMode();
        q.put("sslMode", ssl == null ? "PREFERRED" : ssl.name());
        q.put("connectTimeout", String.valueOf(s.timeoutSeconds() * 1000));
        q.put("socketTimeout", String.valueOf(Math.max(s.timeoutSeconds(), 135) * 1000));
        q.put("allowLoadLocalInfile", "false");
        q.put("allowUrlInLocalInfile", "false");
        q.put("autoDeserialize", "false");
        q.put("allowMultiQueries", "false");
        return "jdbc:mysql://" + s.host() + ":" + s.port() + "/" + s.database() + query(q);
    }

    static String postgres(ConnectionSettings s) {
        Map<String, String> q = new LinkedHashMap<>(s.params());
        q.putIfAbsent("ApplicationName", "bi-platform");
        q.put("sslmode", pgSsl(s.sslMode()));
        q.put("connectTimeout", String.valueOf(s.timeoutSeconds()));
        q.put("loginTimeout", String.valueOf(s.timeoutSeconds()));
        q.put("socketTimeout", String.valueOf(Math.max(s.timeoutSeconds(), 135)));
        q.put("readOnly", "true");
        if (s.schema() != null) {
            q.put("currentSchema", s.schema());
        }
        return "jdbc:postgresql://" + s.host() + ":" + s.port() + "/" + s.database() + query(q);
    }

    /** Values passed the allow-lists above, so none can hold the {@code ;} that ends a property. */
    static String sqlServer(ConnectionSettings s) {
        Map<String, String> q = new LinkedHashMap<>(s.params());
        q.putIfAbsent("applicationName", "bi-platform");
        q.put("databaseName", String.valueOf(s.database()));
        q.put("encrypt", String.valueOf(s.sslMode() != SslMode.DISABLED));
        // Encrypted without checking the certificate, the same as REQUIRED on MySQL and PostgreSQL.
        q.put("trustServerCertificate", "true");
        q.put("loginTimeout", String.valueOf(s.timeoutSeconds()));
        q.put("socketTimeout", String.valueOf(Math.max(s.timeoutSeconds(), 135) * 1000));
        StringBuilder sb = new StringBuilder("jdbc:sqlserver://" + s.host() + ":" + s.port());
        q.forEach((k, v) -> sb.append(';').append(k).append('=').append(v));
        return sb.toString();
    }

    static String clickHouse(ConnectionSettings s) {
        Map<String, String> q = new LinkedHashMap<>(s.params());
        boolean ssl = s.sslMode() == SslMode.REQUIRED;
        q.put("ssl", String.valueOf(ssl));
        if (ssl) {
            q.put("ssl_mode", "TRUST");
        }
        q.put("connection_timeout", String.valueOf(s.timeoutSeconds() * 1000));
        q.putIfAbsent("socket_timeout", String.valueOf(Math.max(s.timeoutSeconds(), 135) * 1000));
        q.put("client_name", "bi-platform");
        // Row limits set on a statement stop the query on the server.
        q.put("jdbc_use_max_result_rows", "true");
        // The SQL the platform writes expects standard behavior: unmatched joins and empty
        // aggregates
        // give NULL, and a name means the column before the alias.
        q.put("clickhouse_setting_join_use_nulls", "1");
        q.put("clickhouse_setting_aggregate_functions_null_for_empty", "1");
        q.put("clickhouse_setting_prefer_column_name_to_alias", "1");
        // Subqueries over Distributed tables are refused otherwise.
        q.put("clickhouse_setting_distributed_product_mode", "global");
        // Reads only; 2 still allows the settings above and per-query limits.
        q.put("clickhouse_setting_readonly", "2");
        return "jdbc:clickhouse://" + s.host() + ":" + s.port() + "/" + s.database() + query(q);
    }

    private static String pgSsl(SslMode mode) {
        if (mode == null) {
            return "prefer";
        }
        return switch (mode) {
            case DISABLED -> "disable";
            case PREFERRED -> "prefer";
            case REQUIRED -> "require";
        };
    }

    private static String query(Map<String, String> q) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : q.entrySet()) {
            sb.append(sb.isEmpty() ? '?' : '&')
                    .append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    private static BiException invalid(String field, String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }
}
