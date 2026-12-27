package io.staffos.app.web;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.TableMeta;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/** 只在已同步的目录内查找。按表、字段的原始顺序分页，类型选项按全部命中统计。 */
public record ColumnSearch(List<ColumnHit> hits, int total, List<String> dataTypes) {
    private static final int PAGE_SIZE = 50;

    public record ColumnHit(String schema, String table, TableMeta.Column column) {}

    static ColumnSearch find(
            List<TableMeta> tables, String query, @Nullable String dataType, int offset) {
        if (offset < 0) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "偏移量不能为负数");
        }
        String needle = query.strip().toLowerCase(Locale.ROOT);
        var hits = new ArrayList<ColumnHit>();
        var types = new TreeSet<String>();
        int total = 0;
        for (TableMeta table : tables) {
            boolean whole =
                    matches(table.qualifiedName(), needle) || matches(table.remarks(), needle);
            for (var column : table.columns()) {
                if (!whole
                        && !matches(column.name(), needle)
                        && !matches(column.remarks(), needle)) {
                    continue;
                }
                types.add(column.dataType());
                if (dataType != null && !dataType.equals(column.dataType())) {
                    continue;
                }
                if (total >= offset && hits.size() < PAGE_SIZE) {
                    hits.add(new ColumnHit(table.schema(), table.name(), column));
                }
                total++;
            }
        }
        return new ColumnSearch(List.copyOf(hits), total, List.copyOf(types));
    }

    private static boolean matches(@Nullable String text, String needle) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(needle);
    }
}
