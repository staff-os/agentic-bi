package io.staffos.datasource.jdbc;

import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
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

/**
 * Reads tables, views and columns through JDBC metadata, or from {@link SystemCatalog} where a
 * driver's metadata falls short. Columns are read in one call for the whole schema; primary keys
 * only for moderately sized schemas, since drivers answer them one table at a time.
 */
public final class MetadataReader {
  private static final int PRIMARY_KEY_TABLE_LIMIT = 300;
  private static final Set<String> SYSTEM_SCHEMAS =
      Set.of("information_schema", "pg_catalog", "performance_schema", "mysql", "sys");

  /**
   * The tables read, and whether the limit cut the list short.
   *
   * @param tables tables in schema and name order
   * @param truncated more tables exist than were read
   */
  public record Snapshot(List<TableMeta> tables, boolean truncated) {}

  private MetadataReader() {}

  public static Snapshot read(
      Connection c, DataSourceType type, ConnectionSettings s, int maxTables) throws SQLException {
    if (SystemCatalog.covers(type)) {
      String schema = type.supportsSchema() ? s.schema() : s.database();
      return SystemCatalog.read(c, type, String.valueOf(schema), maxTables);
    }
    DatabaseMetaData md = c.getMetaData();
    String catalog = type.protocol() == DataSourceType.Protocol.MYSQL ? s.database() : null;
    String schemaPattern = type.protocol() == DataSourceType.Protocol.MYSQL ? null : s.schema();
    Map<String, Builder> tables = new LinkedHashMap<>();
    boolean truncated = false;
    try (ResultSet rs =
        md.getTables(
            catalog,
            schemaPattern,
            "%",
            new String[] {"TABLE", "VIEW", "BASE TABLE", "MATERIALIZED VIEW"})) {
      while (rs.next()) {
        String schema = schemaOf(rs, type);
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
                kind != null && kind.toUpperCase(Locale.ROOT).contains("VIEW") ? "VIEW" : "TABLE",
                rs.getString("REMARKS")));
      }
    }
    try (ResultSet rs = md.getColumns(catalog, schemaPattern, "%", "%")) {
      while (rs.next()) {
        Builder t = tables.get(key(schemaOf(rs, type), rs.getString("TABLE_NAME")));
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
        try (ResultSet rs =
            md.getPrimaryKeys(
                catalog,
                type.protocol() == DataSourceType.Protocol.MYSQL ? null : t.schema,
                t.name)) {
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

  private static String schemaOf(ResultSet rs, DataSourceType type) throws SQLException {
    String v =
        type.protocol() == DataSourceType.Protocol.MYSQL
            ? rs.getString("TABLE_CAT")
            : rs.getString("TABLE_SCHEM");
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
