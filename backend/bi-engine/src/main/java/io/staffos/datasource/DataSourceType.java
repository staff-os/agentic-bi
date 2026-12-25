package io.staffos.datasource;

import io.staffos.datasource.ConnectionSettings.SslMode;
import io.staffos.dialect.DialectId;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Connector types the platform knows. Types that are not {@link #available()} are listed in the UI
 * as "coming soon" so users see the roadmap, but cannot be created.
 */
public enum DataSourceType {
    MYSQL("MySQL", TypeGroup.RELATIONAL, 3306, Protocol.MYSQL, true, "5.7 / 8.x"),
    POSTGRESQL("PostgreSQL", TypeGroup.RELATIONAL, 5432, Protocol.POSTGRESQL, true, "12+"),
    SQLSERVER("SQL Server", TypeGroup.RELATIONAL, 1433, Protocol.SQLSERVER, true, "2016+"),
    ORACLE("Oracle", TypeGroup.RELATIONAL, 1521, Protocol.ORACLE, true, "12.2+"),
    STARROCKS("StarRocks", TypeGroup.OLAP, 9030, Protocol.MYSQL, true, "2.5+"),
    DORIS("Apache Doris", TypeGroup.OLAP, 9030, Protocol.MYSQL, true, "1.2+"),
    CLICKHOUSE("ClickHouse", TypeGroup.OLAP, 8123, Protocol.CLICKHOUSE, true, "23.8+"),
    HIVE("Hive", TypeGroup.BIG_DATA, 10000, Protocol.NONE, false, "2.x / 3.x"),
    MAXCOMPUTE("MaxCompute", TypeGroup.BIG_DATA, 0, Protocol.NONE, false, ""),
    FILE("Excel / CSV 上传", TypeGroup.FILE_API, 0, Protocol.NONE, true, "XLSX / XLS / CSV"),
    API("REST API", TypeGroup.FILE_API, 0, Protocol.NONE, false, ""),
    H2("H2 内存库", TypeGroup.EMBEDDED, 0, Protocol.H2, true, "2.x");

    /** How the platform talks to the type; {@code NONE} means no connector yet. */
    public enum Protocol {
        MYSQL,
        POSTGRESQL,
        SQLSERVER,
        ORACLE,
        CLICKHOUSE,
        H2,
        NONE
    }

    /** Groups shown on the type picker. */
    public enum TypeGroup {
        RELATIONAL("关系型数据库"),
        OLAP("OLAP"),
        BIG_DATA("大数据"),
        FILE_API("文件与接口"),
        EMBEDDED("开发环境");

        private final String label;

        TypeGroup(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    private static final Set<String> MYSQL_PARAMS =
            Set.of(
                    "characterEncoding",
                    "serverTimezone",
                    "connectionTimeZone",
                    "useUnicode",
                    "zeroDateTimeBehavior",
                    "allowPublicKeyRetrieval",
                    "useCursorFetch",
                    "defaultFetchSize",
                    "tinyInt1isBit");

    private static final Set<String> POSTGRES_PARAMS =
            Set.of(
                    "ApplicationName",
                    "prepareThreshold",
                    "defaultRowFetchSize",
                    "tcpKeepAlive",
                    "targetServerType");

    /** Nothing here can change how the driver signs in or which certificates it trusts. */
    private static final Set<String> SQLSERVER_PARAMS =
            Set.of(
                    "applicationName",
                    "applicationIntent",
                    "multiSubnetFailover",
                    "packetSize",
                    "sendStringParametersAsUnicode");

    private static final Set<String> ORACLE_PARAMS =
            Set.of("defaultRowPrefetch", "defaultNChar", "oracle.net.keepAlive");

    private static final Set<String> CLICKHOUSE_PARAMS =
            Set.of("compress", "socket_timeout", "use_server_time_zone", "use_time_zone");

    private final String label;
    private final TypeGroup group;
    private final int defaultPort;
    private final Protocol protocol;
    private final boolean available;
    private final String versions;

    DataSourceType(
            String label,
            TypeGroup group,
            int defaultPort,
            Protocol protocol,
            boolean available,
            String versions) {
        this.label = label;
        this.group = group;
        this.defaultPort = defaultPort;
        this.protocol = protocol;
        this.available = available;
        this.versions = versions;
    }

    public String label() {
        return label;
    }

    public TypeGroup group() {
        return group;
    }

    public int defaultPort() {
        return defaultPort;
    }

    public Protocol protocol() {
        return protocol;
    }

    /** A connector exists for the type. */
    public boolean available() {
        return available;
    }

    /** The driver is not shipped: the deployment has to provide it. */
    public boolean needsDriver() {
        return protocol == Protocol.ORACLE;
    }

    public String versions() {
        return versions;
    }

    /** Reached over the network: host and port are required. */
    public boolean needsHost() {
        return protocol != Protocol.H2 && protocol != Protocol.NONE;
    }

    /**
     * Has schemas inside a database (PostgreSQL, SQL Server, Oracle); in the MySQL family and
     * ClickHouse the database is the schema.
     */
    public boolean supportsSchema() {
        return defaultSchema() != null || protocol == Protocol.ORACLE;
    }

    /**
     * The schema used when none is given; null for types without schemas and for Oracle, where it is
     * the account's own.
     */
    public @Nullable String defaultSchema() {
        return switch (protocol) {
            case POSTGRESQL -> "public";
            case SQLSERVER -> "dbo";
            default -> null;
        };
    }

    /**
     * Transport security the type offers, the default first. SQL Server and ClickHouse cannot fall
     * back to plain text on their own, so "preferred" would promise something that does not happen.
     */
    public List<SslMode> sslModes() {
        return switch (protocol) {
            case MYSQL, POSTGRESQL, ORACLE ->
                    List.of(SslMode.PREFERRED, SslMode.REQUIRED, SslMode.DISABLED);
            case SQLSERVER -> List.of(SslMode.REQUIRED, SslMode.DISABLED);
            case CLICKHOUSE -> List.of(SslMode.DISABLED, SslMode.REQUIRED);
            case H2, NONE -> List.of();
        };
    }

    /**
     * Whether a table or column is found by its name written without quotes, in any case. PostgreSQL
     * and ClickHouse only find lower-case names that way, Oracle only upper-case ones.
     */
    public boolean foundUnquoted(String name) {
        return switch (protocol) {
            case MYSQL, SQLSERVER, H2 -> true;
            case ORACLE -> name.equals(name.toUpperCase(Locale.ROOT));
            default -> name.equals(name.toLowerCase(Locale.ROOT));
        };
    }

    /** Extra connection parameters users may set; everything else is refused. */
    public Set<String> allowedParams() {
        return switch (protocol) {
            case MYSQL -> MYSQL_PARAMS;
            case POSTGRESQL -> POSTGRES_PARAMS;
            case SQLSERVER -> SQLSERVER_PARAMS;
            case ORACLE -> ORACLE_PARAMS;
            case CLICKHOUSE -> CLICKHOUSE_PARAMS;
            default -> Set.of();
        };
    }

    /** Least-privilege grant for a read-only account, shown next to the form. */
    public String grantExample() {
        return switch (this) {
            case MYSQL ->
                    "CREATE USER 'bi_reader'@'%' IDENTIFIED BY '<密码>';\n"
                            + "GRANT SELECT, SHOW VIEW ON <数据库>.* TO 'bi_reader'@'%';";
            case STARROCKS, DORIS ->
                    "CREATE USER 'bi_reader'@'%' IDENTIFIED BY '<密码>';\n"
                            + "GRANT SELECT_PRIV ON <数据库>.* TO 'bi_reader'@'%';";
            case POSTGRESQL ->
                    "CREATE ROLE bi_reader LOGIN PASSWORD '<密码>';\n"
                            + "GRANT CONNECT ON DATABASE <数据库> TO bi_reader;\n"
                            + "GRANT USAGE ON SCHEMA <schema> TO bi_reader;\n"
                            + "GRANT SELECT ON ALL TABLES IN SCHEMA <schema> TO bi_reader;";
            case SQLSERVER ->
                    "CREATE LOGIN bi_reader WITH PASSWORD = '<密码>';\n"
                            + "USE <数据库>;\n"
                            + "CREATE USER bi_reader FOR LOGIN bi_reader WITH DEFAULT_SCHEMA ="
                            + " <schema>;\n"
                            + "GRANT SELECT ON SCHEMA::<schema> TO bi_reader;";
            case ORACLE ->
                    "CREATE USER bi_reader IDENTIFIED BY \"<密码>\";\n"
                            + "GRANT CREATE SESSION TO bi_reader;\n"
                            + "-- 对需要分析的每张表或视图执行\n"
                            + "GRANT SELECT ON <schema>.<表名> TO bi_reader;";
            case CLICKHOUSE ->
                    "CREATE USER bi_reader IDENTIFIED BY '<密码>';\n"
                            + "GRANT SELECT ON <数据库>.* TO bi_reader;";
            default -> "";
        };
    }

    /** 建模使用的 SQL 方言与驱动协议分别选择。 */
    public DialectId dialectId() {
        return switch (this) {
            case MYSQL -> DialectId.MYSQL;
            case POSTGRESQL -> DialectId.POSTGRES;
            case STARROCKS, DORIS -> DialectId.STARROCKS;
            case SQLSERVER -> DialectId.SQLSERVER;
            case ORACLE -> DialectId.ORACLE;
            case CLICKHOUSE -> DialectId.CLICKHOUSE;
            case H2, FILE -> DialectId.H2;
            case HIVE, MAXCOMPUTE, API ->
                    throw new IllegalArgumentException("Unsupported type for modeling: " + this);
        };
    }
}
