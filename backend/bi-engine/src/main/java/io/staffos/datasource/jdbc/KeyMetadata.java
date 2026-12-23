package io.staffos.datasource.jdbc;

import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** 按需读取当前物理表的键，避免把旧同步记录当作关联证明。 */
public record KeyMetadata(boolean current, List<String> primary, List<Foreign> foreign) {
  public record Pair(String from, String to) {}

  public record Foreign(String table, List<Pair> keys) {}

  public static KeyMetadata unknown() {
    return new KeyMetadata(false, List.of(), List.of());
  }

  public static KeyMetadata read(Connection c, DataSourceType type, TableMeta t)
      throws SQLException {
    boolean mysql = type.protocol() == DataSourceType.Protocol.MYSQL;
    var actual = mysql ? c.getCatalog() : c.getSchema();
    if (actual == null || !actual.equals(t.schema())) {
      return unknown();
    }
    if (SystemCatalog.covers(type)) {
      return fromCatalog(c, type, t);
    }
    return fromDriver(c, mysql, true, t);
  }

  private static KeyMetadata fromCatalog(Connection c, DataSourceType type, TableMeta t)
      throws SQLException {
    var live = SystemCatalog.table(c, type, t.schema(), t.name());
    if (live == null || !live.columns().equals(t.columns())) {
      return unknown();
    }
    // ClickHouse 的主键只决定排序，允许重复，也没有外键，不能作为关联依据。
    return type.protocol() == DataSourceType.Protocol.CLICKHOUSE
        ? new KeyMetadata(true, List.of(), List.of())
        : fromDriver(c, false, false, t);
  }

  /** 从驱动读取主键和外键。{@code compare} 表示还要核对字段是否与同步记录一致。 */
  private static KeyMetadata fromDriver(Connection c, boolean mysql, boolean compare, TableMeta t)
      throws SQLException {
    String catalog = mysql ? t.schema() : null;
    String schema = mysql ? null : t.schema();
    var md = c.getMetaData();
    var pk = new TreeMap<Integer, String>();
    try (var rs = md.getPrimaryKeys(catalog, schema, t.name())) {
      while (rs.next()) {
        if (pk.put(rs.getInt("KEY_SEQ"), rs.getString("COLUMN_NAME")) != null) {
          return unknown();
        }
      }
    }
    if (compare && !unchanged(md, mysql, catalog, schema, t, pk)) {
      return unknown();
    }
    Map<String, TreeMap<Integer, Pair>> keys = new TreeMap<>();
    Map<String, String> targets = new TreeMap<>();
    try (var rs = md.getImportedKeys(catalog, schema, t.name())) {
      while (rs.next()) {
        // 跨模式外键仅保留占用的主表列，防止回退到当前模式的同名表。
        boolean same = t.schema().equals(rs.getString(mysql ? "PKTABLE_CAT" : "PKTABLE_SCHEM"));
        String table = same ? rs.getString("PKTABLE_NAME") : "";
        String id = table + "|" + Objects.toString(rs.getString("FK_NAME"), "");
        targets.put(id, table);
        var tuple = keys.computeIfAbsent(id, k -> new TreeMap<>());
        if (tuple.put(
                rs.getInt("KEY_SEQ"),
                new Pair(rs.getString("FKCOLUMN_NAME"), rs.getString("PKCOLUMN_NAME")))
            != null) {
          return unknown();
        }
      }
    }
    List<Foreign> edges = new ArrayList<>();
    for (var e : keys.entrySet()) {
      if (e.getValue().firstKey() != 1 || e.getValue().lastKey() != e.getValue().size()) {
        return unknown();
      }
      edges.add(new Foreign(targets.get(e.getKey()), List.copyOf(e.getValue().values())));
    }
    return new KeyMetadata(true, List.copyOf(pk.values()), List.copyOf(edges));
  }

  private static boolean unchanged(
      java.sql.DatabaseMetaData md,
      boolean mysql,
      String catalog,
      String schema,
      TableMeta t,
      Map<Integer, String> pk)
      throws SQLException {
    // getColumns 的表名参数是模式。对返回结果再次按真实表名和模式名过滤。
    var cols = new TreeMap<Integer, TableMeta.Column>();
    String escape = md.getSearchStringEscape();
    String pattern =
        escape == null || escape.isEmpty() ? t.name() : t.name().replace("_", escape + "_");
    try (var rs = md.getColumns(catalog, schema, pattern, "%")) {
      while (rs.next()) {
        if (!t.name().equals(rs.getString("TABLE_NAME"))
            || !t.schema().equals(rs.getString(mysql ? "TABLE_CAT" : "TABLE_SCHEM"))) {
          continue;
        }
        String name = rs.getString("COLUMN_NAME");
        String note = rs.getString("REMARKS");
        cols.put(
            rs.getInt("ORDINAL_POSITION"),
            new TableMeta.Column(
                name,
                rs.getString("TYPE_NAME"),
                "YES".equalsIgnoreCase(rs.getString("IS_NULLABLE")),
                pk.containsValue(name),
                note == null || note.isBlank() ? null : note));
      }
    }
    return List.copyOf(cols.values()).equals(t.columns());
  }
}
