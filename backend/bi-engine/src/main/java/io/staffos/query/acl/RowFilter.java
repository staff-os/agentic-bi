package io.staffos.query.acl;

import io.staffos.semantic.model.Dataset.DatasetField;
import java.util.List;

/** A row condition the permission engine adds to every read of a dataset. */
public sealed interface RowFilter permits RowFilter.In, RowFilter.AnyOf {

    /**
     * The field's value is one of the values, or none of them when excluded. No values means no rows,
     * and so does an empty field value either way.
     *
     * @param field dataset field
     * @param values allowed or excluded values
     * @param exclude 取值不在列表中的行才可见
     */
    record In(DatasetField field, List<String> values, boolean exclude) implements RowFilter {
        public In {
            values = List.copyOf(values);
        }

        public In(DatasetField field, List<String> values) {
            this(field, values, false);
        }

        /** SQL 中的比较写法，前后带空格。 */
        public String operator() {
            return exclude ? " NOT IN " : " IN ";
        }
    }

    /**
     * At least one branch holds, where a branch holds when all of its conditions do; no branches
     * means no rows.
     *
     * @param branches the branches
     */
    record AnyOf(List<List<In>> branches) implements RowFilter {
        public AnyOf {
            branches = branches.stream().map(List::copyOf).toList();
        }
    }
}
