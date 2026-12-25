package io.staffos.query.exec;

import java.util.List;
import java.util.Map;

/**
 * Rows returned by an executor, in column order.
 *
 * @param columns column names
 * @param rows one map per row, keyed by column name
 */
public record RowSet(List<String> columns, List<Map<String, Object>> rows) {
    public RowSet {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
    }
}
