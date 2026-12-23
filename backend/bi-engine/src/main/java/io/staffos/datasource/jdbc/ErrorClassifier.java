package io.staffos.datasource.jdbc;

import io.staffos.datasource.ErrorKind;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLException;

/**
 * Maps driver failures to {@link ErrorKind}. Uses the cause chain first (socket and TLS errors are
 * the same for every driver), then SQLSTATE classes and vendor codes.
 */
public final class ErrorClassifier {
  private static final int MYSQL_ACCESS_DENIED_USER = 1045;
  private static final int MYSQL_ACCESS_DENIED_DB = 1044;
  private static final int MYSQL_UNKNOWN_DB = 1049;
  private static final int H2_DATABASE_NOT_FOUND = 90146;
  private static final int H2_WRONG_USER_OR_PASSWORD = 28000;

  /** Unknown column, analysis error, unknown table. */
  private static final Set<Integer> MYSQL_BAD_STATEMENT = Set.of(1054, 1064, 1146);

  private static final Set<Integer> SQLSERVER_AUTH = Set.of(18456, 18452, 18470, 18486, 18487);
  private static final int SQLSERVER_CANNOT_OPEN_DATABASE = 4060;

  /** 229 and 916 are missing grants; 50000 is {@link SessionCheck} refusing the default schema. */
  private static final Set<Integer> SQLSERVER_PRIVILEGE = Set.of(229, 230, 916, 50_000);

  private static final Set<Integer> CLICKHOUSE_AUTH = Set.of(192, 193, 194, 516);
  private static final int CLICKHOUSE_UNKNOWN_DATABASE = 81;
  private static final int CLICKHOUSE_TIMEOUT = 159;

  /** 497 is a missing grant; 164 an account that may not change query settings. */
  private static final Set<Integer> CLICKHOUSE_PRIVILEGE = Set.of(164, 497);

  /** Syntax error, unknown column, unknown table, unresolved qualified name. */
  private static final Set<Integer> SQLSERVER_BAD_STATEMENT = Set.of(102, 207, 208, 4104);

  /** Unknown column (by table, by name), unknown table, syntax error, unknown database. */
  private static final Set<Integer> CLICKHOUSE_BAD_STATEMENT = Set.of(16, 47, 60, 62, 81);

  private ErrorClassifier() {}

  public static ErrorKind classify(Throwable failure) {
    if (String.valueOf(failure.getMessage())
        .toLowerCase(Locale.ROOT)
        .contains("no suitable driver")) {
      return ErrorKind.DRIVER;
    }
    ErrorKind byCause = byCause(failure);
    if (byCause != null) {
      return byCause;
    }
    for (Throwable t = failure; t != null; t = t.getCause()) {
      if (t instanceof SQLException e) {
        ErrorKind k = bySqlException(e);
        if (k != null) {
          return k;
        }
      }
    }
    return ErrorKind.UNKNOWN;
  }

  /**
   * Whether the database refused the statement itself (unknown column or table, no privilege),
   * rather than failing to answer. StarRocks and Doris do not always set the SQLSTATE class; SQL
   * Server and ClickHouse use states of their own, so their codes decide.
   */
  public static boolean brokenStatement(SQLException e) {
    if (e instanceof SQLTimeoutException) {
      return false;
    }
    int code = e.getErrorCode();
    if (from(e, "com.microsoft.sqlserver.")) {
      return SQLSERVER_BAD_STATEMENT.contains(code) || SQLSERVER_PRIVILEGE.contains(code);
    }
    if (from(e, "com.clickhouse.")) {
      return CLICKHOUSE_BAD_STATEMENT.contains(code) || CLICKHOUSE_PRIVILEGE.contains(code);
    }
    String state = e.getSQLState() == null ? "" : e.getSQLState();
    return state.startsWith("42") || MYSQL_BAD_STATEMENT.contains(code);
  }

  private static ErrorKind byCause(Throwable failure) {
    for (Throwable t = failure; t != null; t = t.getCause()) {
      if (t instanceof TimeoutException
          || t instanceof SocketTimeoutException
          || t instanceof SQLTimeoutException) {
        return ErrorKind.TIMEOUT;
      }
      if (t instanceof UnknownHostException
          || t instanceof ConnectException
          || t instanceof NoRouteToHostException) {
        return ErrorKind.NETWORK;
      }
      if (t instanceof SSLException) {
        return ErrorKind.SSL;
      }
    }
    return null;
  }

  /** Codes of one vendor mean something else to another, so the driver's classes decide. */
  private static ErrorKind byVendor(SQLException e, int code) {
    if (from(e, "com.microsoft.sqlserver.")) {
      return SQLSERVER_AUTH.contains(code)
          ? ErrorKind.AUTH
          : code == SQLSERVER_CANNOT_OPEN_DATABASE
              ? ErrorKind.DATABASE_NOT_FOUND
              : SQLSERVER_PRIVILEGE.contains(code) ? ErrorKind.PRIVILEGE : null;
    }
    if (from(e, "com.clickhouse.")) {
      return CLICKHOUSE_AUTH.contains(code)
          ? ErrorKind.AUTH
          : code == CLICKHOUSE_UNKNOWN_DATABASE
              ? ErrorKind.DATABASE_NOT_FOUND
              : CLICKHOUSE_PRIVILEGE.contains(code)
                  ? ErrorKind.PRIVILEGE
                  : code == CLICKHOUSE_TIMEOUT ? ErrorKind.TIMEOUT : null;
    }
    return null;
  }

  /** ClickHouse reports plain SQLExceptions around its own exception. */
  private static boolean from(SQLException e, String driver) {
    Throwable cause = e.getCause();
    return e.getClass().getName().startsWith(driver)
        || cause != null && cause.getClass().getName().startsWith(driver);
  }

  private static ErrorKind bySqlException(SQLException e) {
    String state = e.getSQLState() == null ? "" : e.getSQLState();
    int code = e.getErrorCode();
    ErrorKind own = byVendor(e, code);
    if (own != null) {
      return own;
    }
    if (code == MYSQL_ACCESS_DENIED_USER
        || code == H2_WRONG_USER_OR_PASSWORD
        || state.equals("28000")
        || state.equals("28P01")) {
      return ErrorKind.AUTH;
    }
    if (code == MYSQL_UNKNOWN_DB || code == H2_DATABASE_NOT_FOUND || state.equals("3D000")) {
      return ErrorKind.DATABASE_NOT_FOUND;
    }
    if (code == MYSQL_ACCESS_DENIED_DB || state.equals("42501")) {
      return ErrorKind.PRIVILEGE;
    }
    if (state.startsWith("08")) {
      String msg = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
      if (msg.contains("timed out") || msg.contains("timeout")) {
        return ErrorKind.TIMEOUT;
      }
      if (msg.contains("ssl")) {
        return ErrorKind.SSL;
      }
      return ErrorKind.NETWORK;
    }
    return null;
  }
}
