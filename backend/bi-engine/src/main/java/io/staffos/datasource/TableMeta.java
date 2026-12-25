package io.staffos.datasource;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A table or view read from a data source.
 *
 * @param schema schema (MySQL family: the database); empty string when the source has none
 * @param name table name, as the database spells it
 * @param type {@code TABLE} or {@code VIEW}
 * @param remarks the database comment
 * @param columns columns in ordinal order
 */
public record TableMeta(
        String schema, String name, String type, @Nullable String remarks, List<Column> columns) {

    public TableMeta {
        columns = List.copyOf(columns);
    }

    /**
     * A column.
     *
     * @param name name
     * @param dataType the database's type name, e.g. {@code VARCHAR}
     * @param nullable may hold nulls
     * @param primaryKey part of the primary key
     * @param remarks the database comment
     */
    public record Column(
            String name,
            String dataType,
            boolean nullable,
            boolean primaryKey,
            @Nullable String remarks) {}

    /** Shape used to decide whether a table changed between two syncs. */
    public String signature() {
        StringBuilder sb = new StringBuilder(type);
        for (Column c : columns) {
            sb.append('|')
                    .append(c.name())
                    .append(':')
                    .append(c.dataType())
                    .append(c.nullable() ? '?' : '!');
        }
        return sb.toString();
    }

    /** {@code schema.name}, or the name alone. */
    public String qualifiedName() {
        return schema.isEmpty() ? name : schema + "." + name;
    }
}
