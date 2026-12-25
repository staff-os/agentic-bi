package io.staffos.datasource.jdbc;

import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.TableMeta;
import java.sql.Connection;
import java.sql.SQLException;

/** 同一策略负责表同步、实时键复核和自定义 SQL 结果类型归一化。 */
interface JdbcCatalog {
    MetadataReader.Snapshot read(Connection c, ConnectionSettings settings, int maxTables)
            throws SQLException;

    KeyMetadata keys(Connection c, TableMeta table) throws SQLException;

    default String typeName(String raw) {
        return raw;
    }
}
