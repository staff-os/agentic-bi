package io.staffos.datasource.jdbc;

import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.jdbc.MetadataReader.Snapshot;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** JDBC 标准目录。数据库名和模式名在驱动参数与返回列中必须成对使用。 */
enum DriverCatalog implements JdbcCatalog {
    DATABASE("TABLE_CAT", "PKTABLE_CAT") {
        @Override
        Scope scope(@Nullable String name) {
            return new Scope(name, null);
        }

        @Override
        Scope scope(ConnectionSettings settings) {
            return scope(settings.database());
        }

        @Override
        @Nullable String current(Connection c) throws SQLException {
            return c.getCatalog();
        }
    },
    SCHEMA("TABLE_SCHEM", "PKTABLE_SCHEM") {
        @Override
        Scope scope(@Nullable String name) {
            return new Scope(null, name);
        }

        @Override
        Scope scope(ConnectionSettings settings) {
            return scope(settings.schema());
        }

        @Override
        @Nullable String current(Connection c) throws SQLException {
            return c.getSchema();
        }
    };

    record Scope(@Nullable String catalog, @Nullable String schema) {}

    private final String tableColumn;
    private final String primaryTableColumn;

    DriverCatalog(String tableColumn, String primaryTableColumn) {
        this.tableColumn = tableColumn;
        this.primaryTableColumn = primaryTableColumn;
    }

    abstract Scope scope(@Nullable String name);

    abstract Scope scope(ConnectionSettings settings);

    abstract @Nullable String current(Connection c) throws SQLException;

    @Nullable String tableNamespace(ResultSet rs) throws SQLException {
        return rs.getString(tableColumn);
    }

    @Nullable String referencedNamespace(ResultSet rs) throws SQLException {
        return rs.getString(primaryTableColumn);
    }

    @Override
    public KeyMetadata keys(Connection c, TableMeta t) throws SQLException {
        if (!t.schema().equals(current(c))) {
            return KeyMetadata.unknown();
        }
        return KeyMetadata.fromDriver(c, this, t, KeyMetadata.ColumnSource.DRIVER);
    }

    private static final int PRIMARY_KEY_TABLE_LIMIT = 300;
    private static final Set<String> SYSTEM_SCHEMAS =
            Set.of("information_schema", "pg_catalog", "performance_schema", "mysql", "sys");

    @Override
    public Snapshot read(Connection c, ConnectionSettings s, int maxTables) throws SQLException {
        DatabaseMetaData md = c.getMetaData();
        Scope scope = scope(s);
        String catalog = scope.catalog();
        String schemaPattern = scope.schema();
        Map<String, Builder> tables = new LinkedHashMap<>();
        boolean truncated = false;
        try (ResultSet rs =
                md.getTables(
                        catalog,
                        schemaPattern,
                        "%",
                        new String[] {"TABLE", "VIEW", "BASE TABLE", "MATERIALIZED VIEW"})) {
            while (rs.next()) {
                String schema = schemaOf(rs);
                if (SYSTEM_SCHEMAS.contains(schema.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                if (tables.size() >= maxTables) {
                    truncated = true;
                    break;
                }
                String name = rs.getString("TABLE_NAME");
                String kind = rs.getString("TABLE_TYPE");
                tables.put(
                        key(schema, name),
                        new Builder(
                                schema,
                                name,
                                kind != null && kind.toUpperCase(Locale.ROOT).contains("VIEW")
                                        ? "VIEW"
                                        : "TABLE",
                                rs.getString("REMARKS")));
            }
        }
        try (ResultSet rs = md.getColumns(catalog, schemaPattern, "%", "%")) {
            while (rs.next()) {
                Builder t = tables.get(key(schemaOf(rs), rs.getString("TABLE_NAME")));
                if (t != null) {
                    t.columns.add(
                            new Col(
                                    rs.getInt("ORDINAL_POSITION"),
                                    rs.getString("COLUMN_NAME"),
                                    rs.getString("TYPE_NAME"),
                                    "YES".equalsIgnoreCase(rs.getString("IS_NULLABLE")),
                                    rs.getString("REMARKS")));
                }
            }
        }
        if (tables.size() <= PRIMARY_KEY_TABLE_LIMIT) {
            for (Builder t : tables.values()) {
                try (ResultSet rs = md.getPrimaryKeys(catalog, scope(t.schema).schema(), t.name)) {
                    while (rs.next()) {
                        t.primaryKey.add(rs.getString("COLUMN_NAME"));
                    }
                }
            }
        }
        List<TableMeta> out = new ArrayList<>();
        for (Builder t : tables.values()) {
            out.add(t.build());
        }
        out.sort(Comparator.comparing(TableMeta::schema).thenComparing(TableMeta::name));
        return new Snapshot(out, truncated);
    }

    private String schemaOf(ResultSet rs) throws SQLException {
        String v = tableNamespace(rs);
        return v == null ? "" : v;
    }

    private static String key(String schema, String name) {
        return schema + "\u0000" + name;
    }

    private record Col(int position, String name, String type, boolean nullable, String remarks) {}

    private static final class Builder {
        private final String schema;
        private final String name;
        private final String type;
        private final String remarks;
        private final List<Col> columns = new ArrayList<>();
        private final Set<String> primaryKey = new HashSet<>();

        Builder(String schema, String name, String type, String remarks) {
            this.schema = schema;
            this.name = name;
            this.type = type;
            this.remarks = remarks == null || remarks.isBlank() ? null : remarks;
        }

        TableMeta build() {
            columns.sort(Comparator.comparingInt(Col::position));
            List<TableMeta.Column> cols = new ArrayList<>();
            for (Col c : columns) {
                cols.add(
                        new TableMeta.Column(
                                c.name(),
                                c.type(),
                                c.nullable(),
                                primaryKey.contains(c.name()),
                                c.remarks() == null || c.remarks().isBlank() ? null : c.remarks()));
            }
            return new TableMeta(schema, name, type, remarks, cols);
        }
    }
}
