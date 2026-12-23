package io.staffos.datasource.jdbc;

import io.staffos.datasource.JoinCheck;
import io.staffos.datasource.ValueCount;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

/**
 * Small read-only probes used while modeling: whether a join key is unique, how many base rows find
 * a match, and which values a column holds. Table and column names must come from a metadata sync;
 * they are quoted with the driver's quote character.
 */
public final class TableProfiler {
  private static final int DUPLICATE_SAMPLES = 5;

  private TableProfiler() {}

  /**
   * Checks a join from {@code base} to {@code lookup}.
   *
   * @param baseColumns base table columns, pairwise equal to {@code lookupColumns}
   * @param sampleRows how many base rows to look at for the match rate
   */
  public static JoinCheck checkJoin(
      Connection c,
      String base,
      String lookup,
      List<String> baseColumns,
      List<String> lookupColumns,
      int sampleRows,
      Duration timeout)
      throws SQLException {
    String q = quote(c);
    return checkJoinFrom(
        c, quoted(base, q), lookup, baseColumns, lookupColumns, sampleRows, timeout, false);
  }

  /**
   * Checks a join from a validated read-only SQL base query to {@code lookup}.
   *
   * @param baseSql validated read-only SQL subquery (without surrounding parentheses)
   * @param baseColumns base result columns, pairwise equal to {@code lookupColumns}
   * @param sampleRows how many base rows to look at for the match rate
   */
  public static JoinCheck checkJoinSql(
      Connection c,
      String baseSql,
      String lookup,
      List<String> baseColumns,
      List<String> lookupColumns,
      int sampleRows,
      Duration timeout)
      throws SQLException {
    return checkJoinFrom(
        c,
        "(" + baseSql + ") bi_sq",
        lookup,
        baseColumns,
        lookupColumns,
        sampleRows,
        timeout,
        false);
  }

  /** 自动发现只取统计量。重复键检查不读取实际键值。 */
  public static JoinCheck inspect(
      Connection c, String base, String lookup, List<String> left, List<String> right)
      throws SQLException {
    return checkJoinFrom(
        c, quoted(base, quote(c)), lookup, left, right, 10000, Duration.ofSeconds(3), true);
  }

  private static JoinCheck checkJoinFrom(
      Connection c,
      String baseFrom,
      String lookup,
      List<String> baseColumns,
      List<String> lookupColumns,
      int sampleRows,
      Duration timeout,
      boolean summary)
      throws SQLException {
    String q = quote(c);
    StringJoiner keys = new StringJoiner(", ");
    StringJoiner notNull = new StringJoiner(" AND ");
    for (String col : lookupColumns) {
      keys.add(quoted(col, q));
      notNull.add(quoted(col, q) + " IS NOT NULL");
    }
    List<String> duplicates = new ArrayList<>();
    String dupSql =
        "SELECT "
            + (summary ? "1" : keys)
            + " FROM "
            + quoted(lookup, q)
            + " WHERE "
            + notNull
            + " GROUP BY "
            + keys
            + " HAVING COUNT(*) > 1";
    try (PreparedStatement ps = c.prepareStatement(dupSql)) {
      ps.setMaxRows(DUPLICATE_SAMPLES);
      ps.setQueryTimeout(seconds(timeout));
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next() && duplicates.size() < DUPLICATE_SAMPLES) {
          if (summary) {
            return new JoinCheck(true, false, List.of(), 0, 0, null);
          }
          StringJoiner v = new StringJoiner(" / ");
          for (int i = 1; i <= lookupColumns.size(); i++) {
            v.add(String.valueOf(rs.getObject(i)));
          }
          duplicates.add(v.toString());
        }
      }
    }
    StringJoiner sampleCols = new StringJoiner(", ");
    StringJoiner missing = new StringJoiner(" OR ");
    StringJoiner on = new StringJoiner(" AND ");
    for (int i = 0; i < baseColumns.size(); i++) {
      missing.add("b.k" + i + " IS NULL");
      sampleCols.add(quoted(baseColumns.get(i), q) + " AS k" + i);
      on.add("b.k" + i + " = l." + quoted(lookupColumns.get(i), q));
    }
    boolean top = "Microsoft SQL Server".equals(c.getMetaData().getDatabaseProductName());
    String probe = "l." + quoted(lookupColumns.get(0), q);
    String matchSql =
        "SELECT COUNT(*), COUNT("
            + probe
            + ")"
            + (summary ? ", COUNT(CASE WHEN " + missing + " THEN 1 END)" : "")
            + " FROM (SELECT "
            + (top ? "TOP (" + sampleRows + ") " : "")
            + sampleCols
            + " FROM "
            + baseFrom
            + (top ? "" : " LIMIT " + sampleRows)
            + ") b LEFT JOIN (SELECT DISTINCT "
            + keys
            + " FROM "
            + quoted(lookup, q)
            + ") l ON "
            + on;
    try (PreparedStatement ps = c.prepareStatement(matchSql)) {
      ps.setQueryTimeout(seconds(timeout));
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return new JoinCheck(
            true,
            duplicates.isEmpty(),
            duplicates,
            rs.getLong(1),
            rs.getLong(2),
            null,
            summary ? rs.getLong(3) : 0);
      }
    }
  }

  /** The most frequent values of a column, most frequent first; nulls are left out. */
  public static List<ValueCount> distinctValues(
      Connection c, String table, String column, int limit, Duration timeout) throws SQLException {
    String q = quote(c);
    String col = quoted(column, q);
    String sql =
        "SELECT "
            + col
            + ", COUNT(*) FROM "
            + quoted(table, q)
            + " WHERE "
            + col
            + " IS NOT NULL GROUP BY "
            + col
            + " ORDER BY 2 DESC, 1";
    List<ValueCount> out = new ArrayList<>();
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setMaxRows(limit);
      ps.setQueryTimeout(seconds(timeout));
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next() && out.size() < limit) {
          out.add(new ValueCount(String.valueOf(rs.getObject(1)), rs.getLong(2)));
        }
      }
    }
    return out;
  }

  private static String quote(Connection c) throws SQLException {
    String quote = c.getMetaData().getIdentifierQuoteString();
    return quote == null || quote.isBlank() ? "\"" : quote.strip();
  }

  private static String quoted(String identifier, String quote) {
    return PreviewReader.quoted(identifier, quote);
  }

  private static int seconds(Duration timeout) {
    return (int) Math.max(1, timeout.toSeconds());
  }
}
