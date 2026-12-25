package io.staffos.semantic.model;

import java.util.List;
import java.util.Map;

/**
 * Physical metadata of one table, used by the SQL gateway.
 *
 * @param dataSource data source key
 * @param name table name
 * @param description what the table holds
 * @param columns columns with sensitivity labels
 * @param rowPolicies per user attribute, a predicate template with {@code :values}, e.g. {@code
 *     area -> "area IN (:values)"}
 */
public record PhysicalTable(
        String dataSource,
        String name,
        String description,
        List<Column> columns,
        Map<String, String> rowPolicies) {

    public PhysicalTable {
        columns = io.staffos.common.Copies.list(columns);
        rowPolicies = io.staffos.common.Copies.map(rowPolicies);
    }

    /**
     * A physical column.
     *
     * @param name column name
     * @param type SQL type
     * @param sensitivity 0 public .. 3 secret
     * @param description meaning
     */
    public record Column(String name, String type, int sensitivity, String description) {}
}
