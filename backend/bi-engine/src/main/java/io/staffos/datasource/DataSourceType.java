package io.staffos.datasource;

import java.util.Set;

/**
 * Connector types the platform knows. Types that are not {@link #available()} are listed in the UI
 * as "coming soon" so users see the roadmap, but cannot be created.
 */
public enum DataSourceType {
  MYSQL("MySQL", TypeGroup.RELATIONAL, 3306, Protocol.MYSQL, true, "5.7 / 8.x"),
  POSTGRESQL("PostgreSQL", TypeGroup.RELATIONAL, 5432, Protocol.POSTGRESQL, true, "12+"),
  SQLSERVER("SQL Server", TypeGroup.RELATIONAL, 1433, Protocol.NONE, false, "2016+"),
  ORACLE("Oracle", TypeGroup.RELATIONAL, 1521, Protocol.NONE, false, "11g+"),
  STARROCKS("StarRocks", TypeGroup.OLAP, 9030, Protocol.MYSQL, true, "2.5+"),
  DORIS("Apache Doris", TypeGroup.OLAP, 9030, Protocol.MYSQL, true, "1.2+"),
  CLICKHOUSE("ClickHouse", TypeGroup.OLAP, 8123, Protocol.NONE, false, "22+"),
  HIVE("Hive", TypeGroup.BIG_DATA, 10000, Protocol.NONE, false, "2.x / 3.x"),
  MAXCOMPUTE("MaxCompute", TypeGroup.BIG_DATA, 0, Protocol.NONE, false, ""),
  FILE("Excel / CSV 上传", TypeGroup.FILE_API, 0, Protocol.NONE, true, "XLSX / XLS / CSV"),
  API("REST API", TypeGroup.FILE_API, 0, Protocol.NONE, false, ""),
  H2("H2 内存库", TypeGroup.EMBEDDED, 0, Protocol.H2, true, "2.x");

  /** How the platform talks to the type; {@code NONE} means no connector yet. */
  public enum Protocol {
    MYSQL,
    POSTGRESQL,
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

  public String versions() {
    return versions;
  }

  /** Reached over the network: host and port are required. */
  public boolean needsHost() {
    return protocol == Protocol.MYSQL || protocol == Protocol.POSTGRESQL;
  }

  /** Has schemas inside a database (PostgreSQL); MySQL-family databases are the schema. */
  public boolean supportsSchema() {
    return protocol == Protocol.POSTGRESQL;
  }

  /** Extra connection parameters users may set; everything else is refused. */
  public Set<String> allowedParams() {
    return switch (protocol) {
      case MYSQL -> MYSQL_PARAMS;
      case POSTGRESQL -> POSTGRES_PARAMS;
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
      default -> "";
    };
  }
}
