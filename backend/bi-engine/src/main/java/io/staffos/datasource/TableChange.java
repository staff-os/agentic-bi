package io.staffos.datasource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * How one table differs between two metadata syncs.
 *
 * @param table qualified table name
 * @param kind whether the table is new, gone or changed
 * @param columns what changed in a table that is in both; empty when only the column order did
 */
public record TableChange(String table, Kind kind, List<ColumnChange> columns) {

    /** What happened to a table or column. */
    public enum Kind {
        ADDED,
        REMOVED,
        CHANGED
    }

    /**
     * A changed column.
     *
     * @param name column name
     * @param kind whether the column is new, gone or changed
     * @param from its type before, with {@code NOT NULL} when it applied; null for a new column
     * @param to its type now; null for a removed column
     */
    public record ColumnChange(
            String name, Kind kind, @Nullable String from, @Nullable String to) {}

    public TableChange {
        columns = columns == null ? List.of() : List.copyOf(columns);
    }

    /** Every table that differs, in the order of the newer list, then the removed ones. */
    public static List<TableChange> between(List<TableMeta> before, List<TableMeta> after) {
        Map<String, TableMeta> old = new LinkedHashMap<>();
        before.forEach(t -> old.put(t.qualifiedName(), t));
        List<TableChange> out = new ArrayList<>();
        for (TableMeta t : after) {
            TableMeta prev = old.remove(t.qualifiedName());
            if (prev == null) {
                out.add(new TableChange(t.qualifiedName(), Kind.ADDED, List.of()));
            } else if (!prev.signature().equals(t.signature())) {
                out.add(new TableChange(t.qualifiedName(), Kind.CHANGED, columns(prev, t)));
            }
        }
        old.keySet().forEach(name -> out.add(new TableChange(name, Kind.REMOVED, List.of())));
        return out;
    }

    private static List<ColumnChange> columns(TableMeta before, TableMeta after) {
        Map<String, TableMeta.Column> old = new LinkedHashMap<>();
        before.columns().forEach(c -> old.put(c.name().toLowerCase(Locale.ROOT), c));
        List<ColumnChange> out = new ArrayList<>();
        for (TableMeta.Column c : after.columns()) {
            TableMeta.Column prev = old.remove(c.name().toLowerCase(Locale.ROOT));
            if (prev == null) {
                out.add(new ColumnChange(c.name(), Kind.ADDED, null, type(c)));
            } else if (!type(prev).equals(type(c))) {
                out.add(new ColumnChange(c.name(), Kind.CHANGED, type(prev), type(c)));
            }
        }
        old.values().forEach(c -> out.add(new ColumnChange(c.name(), Kind.REMOVED, type(c), null)));
        return out;
    }

    private static String type(TableMeta.Column c) {
        return c.nullable() ? c.dataType() : c.dataType() + " NOT NULL";
    }
}
