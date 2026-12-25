package io.staffos.datasource.jdbc;

import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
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
        return JdbcAdapter.of(type).catalog().keys(c, t);
    }

    /** 只有系统目录已逐列核对过的表，才可以省略驱动的字段检查。 */
    enum ColumnSource {
        DRIVER,
        VERIFIED_SYSTEM_CATALOG
    }

    static KeyMetadata fromDriver(
            Connection c, DriverCatalog namespace, TableMeta t, ColumnSource columns)
            throws SQLException {
        var scope = namespace.scope(t.schema());
        String catalog = scope.catalog();
        String schema = scope.schema();
        var md = c.getMetaData();
        var pk = new TreeMap<Integer, String>();
        try (var rs = md.getPrimaryKeys(catalog, schema, t.name())) {
            while (rs.next()) {
                if (pk.put(rs.getInt("KEY_SEQ"), rs.getString("COLUMN_NAME")) != null) {
                    return unknown();
                }
            }
        }
        if (columns == ColumnSource.DRIVER && !unchanged(md, namespace, t, pk)) {
            return unknown();
        }
        Map<String, TreeMap<Integer, Pair>> keys = new TreeMap<>();
        Map<String, String> targets = new TreeMap<>();
        try (var rs = md.getImportedKeys(catalog, schema, t.name())) {
            while (rs.next()) {
                // 跨模式外键仅保留占用的主表列，防止回退到当前模式的同名表。
                boolean same = t.schema().equals(namespace.referencedNamespace(rs));
                String table = same ? rs.getString("PKTABLE_NAME") : "";
                String id = table + "|" + Objects.toString(rs.getString("FK_NAME"), "");
                targets.put(id, table);
                var tuple = keys.computeIfAbsent(id, k -> new TreeMap<>());
                if (tuple.put(
                                rs.getInt("KEY_SEQ"),
                                new Pair(
                                        rs.getString("FKCOLUMN_NAME"),
                                        rs.getString("PKCOLUMN_NAME")))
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
            DatabaseMetaData md, DriverCatalog namespace, TableMeta t, Map<Integer, String> pk)
            throws SQLException {
        var scope = namespace.scope(t.schema());
        // getColumns 的表名参数是模式。对返回结果再次按真实表名和模式名过滤。
        var cols = new TreeMap<Integer, TableMeta.Column>();
        String escape = md.getSearchStringEscape();
        String pattern =
                escape == null || escape.isEmpty() ? t.name() : t.name().replace("_", escape + "_");
        try (var rs = md.getColumns(scope.catalog(), scope.schema(), pattern, "%")) {
            while (rs.next()) {
                if (!t.name().equals(rs.getString("TABLE_NAME"))
                        || !t.schema().equals(namespace.tableNamespace(rs))) {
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
