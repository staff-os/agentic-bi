package io.staffos.datasource;

import java.util.List;

/**
 * The first rows of a table.
 *
 * @param columns column names
 * @param rows values per row, in column order
 * @param masked columns whose values were replaced because they are above the user's clearance
 */
public record TablePreview(List<String> columns, List<List<Object>> rows, List<String> masked) {

    /** Shown instead of values the user may not read. */
    public static final String MASK = "******";
}
