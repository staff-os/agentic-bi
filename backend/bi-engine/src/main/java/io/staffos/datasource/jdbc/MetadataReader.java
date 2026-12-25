package io.staffos.datasource.jdbc;

import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** 表、视图和字段同步入口。 */
public final class MetadataReader {
    private MetadataReader() {}

    public record Snapshot(List<TableMeta> tables, boolean truncated) {}

    public static Snapshot read(
            Connection c, DataSourceType type, ConnectionSettings s, int maxTables)
            throws SQLException {
        return JdbcAdapter.of(type).catalog().read(c, s, maxTables);
    }
}
