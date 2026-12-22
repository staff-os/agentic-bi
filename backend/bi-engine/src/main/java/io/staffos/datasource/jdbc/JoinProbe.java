package io.staffos.datasource.jdbc;

import io.staffos.datasource.JoinPair;
import io.staffos.datasource.JoinSearch;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.TableSize;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Finds columns that can join two tables by comparing their values. It only reads, uses synced
 * identifiers and sends sampled values back to the same database they came from.
 */
public final class JoinProbe {
  /** Share of the sampled base values the lookup column must have. */
  public static final double MIN_RATE = 0.9;

  /** Fewer distinct values than this match by chance. */
  static final int MIN_VALUES = 3;

  private static final int SAMPLE_ROWS = 20_000;
  private static final int MAX_VALUES = 200;
  private static final int EXAMPLES = 3;
  private static final Duration STATEMENT = Duration.ofSeconds(5);

  /** Short numbers stored as text coincide as easily as consecutive integers. */
  private static final Pattern PLAIN = Pattern.compile(".|\\d{1,4}");

  private final Connection connection;
  private final String quote;
  private final long deadline;

  private JoinProbe(Connection connection, Duration budget) throws SQLException {
    this.connection = connection;
    String q = connection.getMetaData().getIdentifierQuoteString();
    this.quote = q == null || q.isBlank() ? "\"" : q.strip();
    this.deadline = System.nanoTime() + budget.toNanos();
  }

  /**
   * Compares column pairs until time runs out.
   *
   * @param base base table name, or a validated read-only query when {@code sql}
   */
  public static JoinSearch find(
      Connection c, String base, boolean sql, List<JoinPair> pairs, Duration budget)
      throws SQLException {
    if (pairs.isEmpty()) {
      return new JoinSearch(List.of(), 0);
    }
    JoinProbe p = new JoinProbe(c, budget);
    return p.compare(sql ? "(" + base + ") bi_sq" : p.quoted(base), pairs);
  }

  /** Counts a table's rows and reads the last value of {@code time}, if it has such a column. */
  public static TableSize size(
      Connection c, TableMeta table, @Nullable String time, Duration timeout) throws SQLException {
    JoinProbe p = new JoinProbe(c, timeout);
    String name = p.quoted(table.name());
    if (!table.schema().isEmpty()) {
      name = p.quoted(table.schema()) + "." + name;
    }
    String latest = time == null ? "" : ", MAX(" + p.quoted(time) + ")";
    String sql = "SELECT COUNT(*)" + latest + " FROM " + name;
    try (PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = p.limited(ps).executeQuery()) {
      rs.next();
      Object last = time == null ? null : rs.getObject(2);
      return new TableSize(rs.getLong(1), last == null ? null : String.valueOf(last));
    }
  }

  private JoinSearch compare(String from, List<JoinPair> pairs) throws SQLException {
    Map<String, List<Object>> samples = sample(from, pairs);
    Map<String, Key> keys = new HashMap<>();
    Set<String> failed = new HashSet<>();
    List<JoinSearch.Match> out = new ArrayList<>();
    int unchecked = 0;
    for (JoinPair p : pairs) {
      List<Object> values = samples.getOrDefault(p.baseColumn(), List.of());
      if (values.size() < MIN_VALUES || (!p.related() && plain(values))) {
        continue;
      }
      String id = p.lookup() + "." + p.lookupColumn();
      if (failed.contains(id) || System.nanoTime() > deadline) {
        unchecked++;
        continue;
      }
      try {
        Key key = keys.get(id);
        if (key == null) {
          key = key(p.lookup(), p.lookupColumn());
          keys.put(id, key);
        }
        if (!key.unique() || (key.consecutive() && !p.related())) {
          continue;
        }
        Set<String> found = found(p.lookup(), p.lookupColumn(), values);
        // 不区分大小写的数据库可能返回比样本更多的写法。
        int matched = Math.min(found.size(), values.size());
        if (matched >= MIN_RATE * values.size()) {
          out.add(
              new JoinSearch.Match(
                  p, values.size(), matched, found.stream().limit(EXAMPLES).toList()));
        }
      } catch (SQLException e) {
        // 一列超时后不再重试，把时间留给其他列。
        failed.add(id);
        unchecked++;
      }
    }
    return new JoinSearch(out, unchecked);
  }

  private Map<String, List<Object>> sample(String from, List<JoinPair> pairs) throws SQLException {
    List<String> columns = pairs.stream().map(JoinPair::baseColumn).distinct().toList();
    List<Set<Object>> seen = new ArrayList<>();
    StringJoiner select = new StringJoiner(", ");
    for (String c : columns) {
      select.add(quoted(c));
      seen.add(new LinkedHashSet<>());
    }
    String sql = "SELECT " + select + " FROM " + from + " LIMIT " + SAMPLE_ROWS;
    try (PreparedStatement ps = connection.prepareStatement(sql);
        ResultSet rs = limited(ps).executeQuery()) {
      while (rs.next()) {
        for (int i = 0; i < columns.size(); i++) {
          Object v = rs.getObject(i + 1);
          if (v != null && !String.valueOf(v).isBlank() && seen.get(i).size() < MAX_VALUES) {
            seen.get(i).add(v);
          }
        }
      }
    }
    Map<String, List<Object>> out = new LinkedHashMap<>();
    for (int i = 0; i < columns.size(); i++) {
      out.put(columns.get(i), List.copyOf(seen.get(i)));
    }
    return out;
  }

  /**
   * What a lookup column looks like as a key.
   *
   * @param unique no value repeats
   * @param consecutive whole numbers without large gaps, which any other small number matches
   */
  private record Key(boolean unique, boolean consecutive) {}

  private Key key(String table, String column) throws SQLException {
    String c = quoted(column);
    String sql =
        "SELECT COUNT("
            + c
            + "), COUNT(DISTINCT "
            + c
            + "), MIN("
            + c
            + "), MAX("
            + c
            + ") FROM "
            + quoted(table);
    try (PreparedStatement ps = connection.prepareStatement(sql);
        ResultSet rs = limited(ps).executeQuery()) {
      rs.next();
      long rows = rs.getLong(1);
      long distinct = rs.getLong(2);
      boolean consecutive = false;
      if (rs.getObject(3) instanceof Number min && rs.getObject(4) instanceof Number max) {
        BigDecimal span = new BigDecimal(max.toString()).subtract(new BigDecimal(min.toString()));
        consecutive = span.compareTo(BigDecimal.valueOf(distinct).multiply(BigDecimal.TWO)) < 0;
      }
      return new Key(rows > 0 && rows == distinct, consecutive);
    }
  }

  private Set<String> found(String table, String column, List<Object> values) throws SQLException {
    String c = quoted(column);
    String sql =
        "SELECT DISTINCT "
            + c
            + " FROM "
            + quoted(table)
            + " WHERE "
            + c
            + " IN ("
            + String.join(", ", Collections.nCopies(values.size(), "?"))
            + ")";
    Set<String> out = new LinkedHashSet<>();
    try (PreparedStatement ps = connection.prepareStatement(sql)) {
      for (int i = 0; i < values.size(); i++) {
        ps.setObject(i + 1, values.get(i));
      }
      try (ResultSet rs = limited(ps).executeQuery()) {
        while (rs.next()) {
          out.add(String.valueOf(rs.getObject(1)));
        }
      }
    }
    return out;
  }

  private static boolean plain(List<Object> values) {
    return values.stream()
        .allMatch(v -> v instanceof String s && PLAIN.matcher(s.strip()).matches());
  }

  /** Applies the time limit; the caller closes the statement, also when this fails. */
  private PreparedStatement limited(PreparedStatement ps) throws SQLException {
    long left = Duration.ofNanos(Math.max(0, deadline - System.nanoTime())).toSeconds();
    ps.setQueryTimeout((int) Math.max(1, Math.min(STATEMENT.toSeconds(), left)));
    return ps;
  }

  private String quoted(String identifier) {
    return PreviewReader.quoted(identifier, quote);
  }
}
