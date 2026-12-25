package io.staffos.semantic.model;

import java.util.List;

/**
 * A predicate on a dataset field. Values are rendered as bind parameters, never inlined.
 *
 * @param field dataset field key
 * @param op eq, ne, in, not_in, gt, gte, lt, lte, between, like, is_null
 * @param values one value for scalar operators, several for in / between
 */
public record FieldFilter(String field, String op, List<Object> values) {
    public FieldFilter {
        values = io.staffos.common.Copies.list(values);
    }
}
