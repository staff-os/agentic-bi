package io.staffos.modeling;

import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.PhysicalTable;
import io.staffos.semantic.model.SemanticModel;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Which columns of a synced table a data source preview hides. A level a steward published decides;
 * a column nobody has classified yet is judged by its name and comment, so personal data of a newly
 * connected table does not show before it is modeled.
 */
public final class PreviewMasks {
    private PreviewMasks() {}

    /** Lower-case names of the columns above {@code clearance}. */
    public static Set<String> of(
            SemanticModel model,
            String source,
            DataSourceType type,
            TableMeta table,
            int clearance) {
        Map<String, Integer> published = new HashMap<>();
        model.table(source, table.name())
                .ifPresent(t -> {
                    for (PhysicalTable.Column c : t.columns()) {
                        published.put(c.name().toLowerCase(Locale.ROOT), c.sensitivity());
                    }
                });
        Set<String> modeled = modeledColumns(model, source, table.name());
        Set<String> masked = new HashSet<>();
        for (TableMeta.Column c : table.columns()) {
            String name = c.name().toLowerCase(Locale.ROOT);
            int level = published.getOrDefault(name, 0);
            // Level 0 is also what publishing records for columns the dataset left out.
            if (type == DataSourceType.FILE || level == 0 && !modeled.contains(name)) {
                level = Math.max(level, inferred(type, c, c.name()));
            }
            if (level > clearance) {
                masked.add(name);
            }
        }
        return masked;
    }

    private static int inferred(DataSourceType type, TableMeta.Column c, String name) {
        String remarks = c.remarks();
        int byRemarks = remarks == null ? 0 : FieldInference.fileSensitivity(remarks);
        // File columns are named by position; only their headers say anything.
        return type == DataSourceType.FILE
                ? byRemarks
                : Math.max(FieldInference.sensitivity(name), byRemarks);
    }

    /** Columns a published dataset offers as fields of their own. */
    private static Set<String> modeledColumns(SemanticModel model, String source, String table) {
        Set<String> out = new HashSet<>();
        for (Dataset ds : model.datasets()) {
            if (!ds.dataSource().equals(source)) {
                continue;
            }
            Set<String> aliases = new HashSet<>();
            if (ds.readsBase(table)) {
                aliases.add(ds.baseAlias());
            }
            for (Dataset.Join j : ds.joins()) {
                if (j.table().equalsIgnoreCase(table)) {
                    aliases.add(j.alias());
                }
            }
            for (Dataset.DatasetField f : ds.fields()) {
                int dot = f.expr().indexOf('.');
                if (dot > 0 && aliases.contains(f.expr().substring(0, dot))) {
                    out.add(f.expr().substring(dot + 1).toLowerCase(Locale.ROOT));
                }
            }
        }
        return out;
    }
}
