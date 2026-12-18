package io.staffos.query.acl;

import io.staffos.semantic.model.Dataset.DatasetField;
import java.util.List;

/** A row condition the permission engine adds to every read of a dataset. */
public sealed interface RowFilter permits RowFilter.In, RowFilter.AnyOf {

  /**
   * The field's value is one of the values; no values means no rows.
   *
   * @param field dataset field
   * @param values allowed values
   */
  record In(DatasetField field, List<String> values) implements RowFilter {
    public In {
      values = List.copyOf(values);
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
