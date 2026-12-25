package io.staffos.datasource.jdbc;

import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.TableMeta;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** 从 SQL Server、Oracle 和 ClickHouse 的系统表读取字段、注释及键。 */
abstract class SystemCatalog implements JdbcCatalog {
    private static final String SQLSERVER_TABLES =
            """
            SELECT o.name AS table_name, CASE o.type WHEN 'V' THEN 'VIEW' ELSE 'TABLE' END AS kind,
              CAST(p.value AS NVARCHAR(4000)) AS remarks
            FROM sys.objects o
            JOIN sys.schemas s ON s.schema_id = o.schema_id
            LEFT JOIN sys.extended_properties p
              ON p.class = 1 AND p.major_id = o.object_id AND p.minor_id = 0 AND p.name = 'MS_Description'
            WHERE s.name = ? AND (? = '' OR o.name = ?) AND o.type IN ('U', 'V') AND o.is_ms_shipped = 0
            ORDER BY o.name\
            """;

    /** Types built on others report the built-in one; CLR types have none and keep their own name. */
    private static final String SQLSERVER_COLUMNS =
            """
            SELECT o.name AS table_name, c.name AS column_name,
              COALESCE(TYPE_NAME(c.system_type_id), TYPE_NAME(c.user_type_id)) AS type_name,
              CAST(c.is_nullable AS INT) AS is_nullable,
              CASE WHEN k.column_id IS NULL THEN 0 ELSE 1 END AS is_key,
              CAST(p.value AS NVARCHAR(4000)) AS remarks
            FROM sys.columns c
            JOIN sys.objects o ON o.object_id = c.object_id
            JOIN sys.schemas s ON s.schema_id = o.schema_id
            LEFT JOIN (
              SELECT ic.object_id, ic.column_id FROM sys.index_columns ic
              JOIN sys.indexes i ON i.object_id = ic.object_id AND i.index_id = ic.index_id
              WHERE i.is_primary_key = 1
            ) k ON k.object_id = c.object_id AND k.column_id = c.column_id
            LEFT JOIN sys.extended_properties p
              ON p.class = 1 AND p.major_id = c.object_id AND p.minor_id = c.column_id
                AND p.name = 'MS_Description'
            WHERE s.name = ? AND (? = '' OR o.name = ?) AND o.type IN ('U', 'V') AND o.is_ms_shipped = 0
            ORDER BY o.name, c.column_id\
            """;

    // Oracle 将空字符串视为 NULL，过滤回收站、物化视图日志及临时表。
    private static final String ORACLE_TABLES =
            """
            SELECT o.object_name AS table_name, o.object_type AS kind, c.comments AS remarks
            FROM all_objects o
            LEFT JOIN all_tab_comments c ON c.owner = o.owner AND c.table_name = o.object_name
            WHERE o.owner = ? AND (? IS NULL OR o.object_name = ?) AND o.object_type IN ('TABLE', 'VIEW')
              AND o.temporary = 'N' AND o.secondary = 'N' AND o.object_name NOT LIKE 'BIN$%'
              AND o.object_name NOT LIKE 'MLOG$%' AND o.object_name NOT LIKE 'RUPD$%'
            ORDER BY o.object_name\
            """;

    private static final String ORACLE_COLUMNS =
            """
            SELECT t.table_name AS table_name, t.column_name AS column_name, t.data_type AS type_name,
              CASE t.nullable WHEN 'Y' THEN 1 ELSE 0 END AS is_nullable,
              CASE WHEN k.column_name IS NULL THEN 0 ELSE 1 END AS is_key, c.comments AS remarks
            FROM all_tab_columns t
            LEFT JOIN (
              SELECT cc.owner, cc.table_name, cc.column_name FROM all_cons_columns cc
              JOIN all_constraints p
                ON p.owner = cc.owner AND p.constraint_name = cc.constraint_name
              WHERE p.constraint_type = 'P'
            ) k ON k.owner = t.owner AND k.table_name = t.table_name AND k.column_name = t.column_name
            LEFT JOIN all_col_comments c
              ON c.owner = t.owner AND c.table_name = t.table_name AND c.column_name = t.column_name
            WHERE t.owner = ? AND (? IS NULL OR t.table_name = ?)
            ORDER BY t.table_name, t.column_id\
            """;

    /** Tables named {@code .inner...} hold the rows of materialized views. */
    private static final String CLICKHOUSE_TABLES =
            """
            SELECT name AS table_name, if(engine LIKE '%View', 'VIEW', 'TABLE') AS kind,
              comment AS remarks
            FROM system.tables
            WHERE database = ? AND (? = '' OR name = ?) AND NOT startsWith(name, '.inner')
              AND is_temporary = 0
            ORDER BY name\
            """;

    /** ClickHouse primary keys only sort the data and may repeat, so no column is marked as one. */
    private static final String CLICKHOUSE_COLUMNS =
            """
            SELECT table AS table_name, name AS column_name, type AS type_name, 0 AS is_nullable,
              0 AS is_key, comment AS remarks
            FROM system.columns
            WHERE database = ? AND (? = '' OR table = ?) AND NOT startsWith(table, '.inner')
              AND default_kind <> 'EPHEMERAL'
            ORDER BY table, position\
            """;

    /** Wrappers that change how a value is stored but not what it is. */
    private static final Set<String> TRANSPARENT = Set.of("NULLABLE", "LOWCARDINALITY");

    static final SystemCatalog SQLSERVER =
            new SchemaCatalog(SQLSERVER_TABLES, SQLSERVER_COLUMNS) {
                @Override
                public String typeName(String raw) {
                    return sqlServerType(raw);
                }
            };

    static final SystemCatalog ORACLE =
            new SchemaCatalog(ORACLE_TABLES, ORACLE_COLUMNS) {
                @Override
                public String typeName(String raw) {
                    return oracleType(raw);
                }
            };

    /** 按模式定位表，系统表核对结构后再从驱动读取有序主键和外键。 */
    private abstract static class SchemaCatalog extends SystemCatalog {
        SchemaCatalog(String tables, String columns) {
            super(tables, columns);
        }

        @Override
        String namespace(ConnectionSettings settings) {
            return String.valueOf(settings.schema());
        }

        @Override
        boolean nullable(ResultSet rs, String raw) throws SQLException {
            return rs.getInt("is_nullable") == 1;
        }

        @Override
        KeyMetadata verifiedKeys(Connection c, TableMeta t) throws SQLException {
            return KeyMetadata.fromDriver(
                    c, DriverCatalog.SCHEMA, t, KeyMetadata.ColumnSource.VERIFIED_SYSTEM_CATALOG);
        }
    }

    static final SystemCatalog CLICKHOUSE =
            new SystemCatalog(CLICKHOUSE_TABLES, CLICKHOUSE_COLUMNS) {
                @Override
                String namespace(ConnectionSettings settings) {
                    return String.valueOf(settings.database());
                }

                @Override
                public String typeName(String raw) {
                    return clickHouseType(raw);
                }

                @Override
                boolean nullable(ResultSet rs, String raw) {
                    return clickHouseNullable(raw);
                }

                @Override
                KeyMetadata verifiedKeys(Connection c, TableMeta t) {
                    // 排序键允许重复，不能作为关联依据。
                    return new KeyMetadata(true, List.of(), List.of());
                }
            };

    private final String tablesSql;
    private final String columnsSql;

    private SystemCatalog(String tablesSql, String columnsSql) {
        this.tablesSql = tablesSql;
        this.columnsSql = columnsSql;
    }

    abstract String namespace(ConnectionSettings settings);

    abstract boolean nullable(ResultSet rs, String raw) throws SQLException;

    abstract KeyMetadata verifiedKeys(Connection c, TableMeta table) throws SQLException;

    @Override
    public final MetadataReader.Snapshot read(
            Connection c, ConnectionSettings settings, int maxTables) throws SQLException {
        return read(c, namespace(settings), "", maxTables);
    }

    @Override
    public final KeyMetadata keys(Connection c, TableMeta table) throws SQLException {
        if (!table.schema().equals(c.getSchema())) {
            return KeyMetadata.unknown();
        }
        // 数据库可能忽略大小写。只接受名称和字段都精确匹配的实时记录。
        var live = read(c, table.schema(), table.name(), Integer.MAX_VALUE).tables();
        for (TableMeta candidate : live) {
            if (candidate.name().equals(table.name())
                    && candidate.columns().equals(table.columns())) {
                return verifiedKeys(c, table);
            }
        }
        return KeyMetadata.unknown();
    }

    private MetadataReader.Snapshot read(Connection c, String schema, String only, int maxTables)
            throws SQLException {
        Map<String, TableMeta> tables = new LinkedHashMap<>();
        Map<String, List<TableMeta.Column>> columns = new LinkedHashMap<>();
        boolean truncated = false;
        try (PreparedStatement ps = prepare(c, tablesSql, schema, only);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                if (tables.size() >= maxTables) {
                    truncated = true;
                    break;
                }
                String name = rs.getString("table_name");
                tables.put(
                        name,
                        new TableMeta(
                                schema,
                                name,
                                rs.getString("kind"),
                                text(rs.getString("remarks")),
                                List.of()));
                columns.put(name, new ArrayList<>());
            }
        }
        try (PreparedStatement ps = prepare(c, columnsSql, schema, only);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                List<TableMeta.Column> of = columns.get(rs.getString("table_name"));
                if (of == null) {
                    continue;
                }
                String raw = String.valueOf(rs.getString("type_name"));
                of.add(
                        new TableMeta.Column(
                                rs.getString("column_name"),
                                typeName(raw),
                                nullable(rs, raw),
                                rs.getInt("is_key") == 1,
                                text(rs.getString("remarks"))));
            }
        }
        List<TableMeta> out = new ArrayList<>();
        tables.forEach((name, t) ->
                out.add(new TableMeta(schema, name, t.type(), t.remarks(), columns.get(name))));
        return new MetadataReader.Snapshot(out, truncated);
    }

    private static PreparedStatement prepare(Connection c, String sql, String schema, String only)
            throws SQLException {
        PreparedStatement ps = c.prepareStatement(sql);
        try {
            ps.setString(1, schema);
            ps.setString(2, only);
            ps.setString(3, only);
            return ps;
        } catch (SQLException e) {
            ps.close();
            throw e;
        }
    }

    /** SQL Server's {@code timestamp} is a row version number, not a time. */
    static String sqlServerType(String type) {
        String t = type.toLowerCase(Locale.ROOT);
        // A result column may still carry "identity".
        int space = t.indexOf(' ');
        t = space < 0 ? t : t.substring(0, space);
        return "timestamp".equals(t) ? "rowversion" : t;
    }

    // Oracle 时间类型的精度不参与字段类型匹配。
    static String oracleType(String type) {
        return type.replaceAll("\\([^)]*\\)", "").replaceAll("\\s+", " ").strip();
    }

    /**
     * The value type without storage wrappers: {@code LowCardinality(Nullable(String))} is a {@code
     * String}. Decimals keep their precision; other arguments (enum values, time zones, element
     * types) are dropped.
     */
    static String clickHouseType(String type) {
        String t = type.strip();
        int open = t.indexOf('(');
        if (open < 0 || !t.endsWith(")")) {
            return t;
        }
        String name = t.substring(0, open);
        String args = t.substring(open + 1, t.length() - 1);
        if (TRANSPARENT.contains(name.toUpperCase(Locale.ROOT))) {
            return clickHouseType(args);
        }
        if ("SimpleAggregateFunction".equalsIgnoreCase(name)) {
            return clickHouseType(args.substring(args.indexOf(',') + 1));
        }
        return name.startsWith("Decimal") ? t : name;
    }

    /** Whether a column can hold NULL. */
    static boolean clickHouseNullable(String type) {
        String t = type.strip();
        if (t.startsWith("LowCardinality(")) {
            t = t.substring("LowCardinality(".length());
        } else if (t.startsWith("SimpleAggregateFunction(")) {
            t = t.substring(t.indexOf(',') + 1).strip();
        }
        return t.startsWith("Nullable(");
    }

    private static @Nullable String text(@Nullable String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
