package io.staffos.datasource.jdbc;

import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.DataSourceType.Protocol;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.jspecify.annotations.Nullable;

/**
 * Whether a new connection reads what its settings say. Queries name tables without a schema, and
 * SQL Server looks those up in the account's own default schema, which a connection cannot change.
 * An account with another default would read same-named tables elsewhere, so it is refused. Oracle
 * lets a connection choose, so every connection does.
 */
final class SessionCheck {
  private static final int TIMEOUT_SECONDS = 5;

  /** SQLSTATE for insufficient privilege, which {@link ErrorClassifier} explains with a grant. */
  private static final String PRIVILEGE = "42501";

  private SessionCheck() {}

  /** Checks a connection opened with {@code s}; throws when it must not be used. */
  static void verify(Connection c, DataSourceType type, ConnectionSettings s) throws SQLException {
    if (type.protocol() == Protocol.SQLSERVER) {
      String actual = c.getSchema();
      if (actual == null || !actual.equalsIgnoreCase(s.schema())) {
        throw new SQLException(message(s), PRIVILEGE);
      }
    } else if (type.protocol() == Protocol.ORACLE) {
      try (Statement st = c.createStatement()) {
        st.setQueryTimeout(TIMEOUT_SECONDS);
        st.execute(oracleSchema(s));
      } catch (SQLException e) {
        if (e.getErrorCode() == ErrorClassifier.ORACLE_NO_SUCH_SCHEMA) {
          throw new SQLException("Schema " + s.schema() + " 不存在", e.getSQLState(), e);
        }
        throw e;
      }
    } else if (type.protocol() == Protocol.CLICKHOUSE) {
      // The driver's own check only pings; a query also proves the database and settings work.
      try (Statement st = c.createStatement()) {
        st.setQueryTimeout(TIMEOUT_SECONDS);
        st.executeQuery("SELECT currentDatabase()").close();
      }
    }
  }

  /** The same as SQL for every pooled connection; null when the type needs none. */
  static @Nullable String initSql(DataSourceType type, ConnectionSettings s) {
    if (type.protocol() == Protocol.ORACLE) {
      return oracleSchema(s);
    }
    if (type.protocol() != Protocol.SQLSERVER) {
      return null;
    }
    return "IF ISNULL(SCHEMA_NAME(), N'') <> N'"
        + s.schema()
        + "' RAISERROR(N'"
        + message(s)
        + "', 16, 1)";
  }

  /** The schema passed the name check, so it cannot end the quotes. */
  private static String oracleSchema(ConnectionSettings s) {
    return "ALTER SESSION SET CURRENT_SCHEMA = \"" + s.schema() + "\"";
  }

  /** Holds no quotes: the schema passed the name check and the user name is left out. */
  private static String message(ConnectionSettings s) {
    return "账号的默认 Schema 不是 "
        + s.schema()
        + "。请让数据库管理员执行 ALTER USER <账号> WITH DEFAULT_SCHEMA = "
        + s.schema()
        + "，或在连接设置中改填账号的默认 Schema";
  }
}
