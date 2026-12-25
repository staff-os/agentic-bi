package io.staffos.datasource;

import java.util.List;

/**
 * The validated schema and sample rows of a custom SQL dataset query.
 *
 * @param sql normalized SQL text (trimmed)
 * @param columns inferred columns from the query's result metadata
 * @param rows up to 20 sample rows
 * @param referencedTables synced table names referenced by the SQL
 */
public record SqlDatasetCheck(
        String sql,
        List<TableMeta.Column> columns,
        List<List<Object>> rows,
        List<String> referencedTables) {
    public SqlDatasetCheck {
        columns = List.copyOf(columns);
        rows =
                rows.stream()
                        .map(r ->
                                java.util.Collections.unmodifiableList(
                                        new java.util.ArrayList<>(r)))
                        .toList();
        referencedTables = List.copyOf(referencedTables);
    }
}
