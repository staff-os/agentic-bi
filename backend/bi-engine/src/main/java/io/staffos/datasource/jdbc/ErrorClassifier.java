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
 * the same for every driver), then SQLSTATE classes and the vendor codes of MySQL and H2.
 */
public final class ErrorClassifier {
  private static final int MYSQL_ACCESS_DENIED_USER = 1045;
  private static final int MYSQL_ACCESS_DENIED_DB = 1044;
  private static final int MYSQL_UNKNOWN_DB = 1049;
  private static final int H2_DATABASE_NOT_FOUND = 90146;
  private static final int H2_WRONG_USER_OR_PASSWORD = 28000;

  /** Unknown column, analysis error, unknown table. */
  private static final Set<Integer> MYSQL_BAD_STATEMENT = Set.of(1054, 1064, 1146);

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
   * rather than failing to answer. StarRocks and Doris do not always set the SQLSTATE class.
   */
  public static boolean brokenStatement(SQLException e) {
    if (e instanceof SQLTimeoutException) {
      return false;
    }
    String state = e.getSQLState() == null ? "" : e.getSQLState();
    return state.startsWith("42") || MYSQL_BAD_STATEMENT.contains(e.getErrorCode());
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

  private static ErrorKind bySqlException(SQLException e) {
    String state = e.getSQLState() == null ? "" : e.getSQLState();
    int code = e.getErrorCode();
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
