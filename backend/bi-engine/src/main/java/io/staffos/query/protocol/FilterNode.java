package io.staffos.query.protocol;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A condition tree: {@code {and: [...]}}, {@code {or: [...]}} or a leaf {@code {field, op, value}}.
 * Exactly one form is set.
 *
 * @param and all children must hold
 * @param or one child must hold
 * @param field leaf field
 * @param op leaf operator
 * @param value leaf value: scalar, list (in, not_in, between) or boolean (is_null)
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record FilterNode(
        @Nullable List<FilterNode> and,
        @Nullable List<FilterNode> or,
        @Nullable String field,
        @Nullable String op,
        @Nullable Object value) {

    public static FilterNode leaf(String field, String op, Object value) {
        return new FilterNode(null, null, field, op, value);
    }

    public static FilterNode or(List<FilterNode> children) {
        return new FilterNode(null, children, null, null, null);
    }

    public static FilterNode and(List<FilterNode> children) {
        return new FilterNode(List.copyOf(children), null, null, null, null);
    }

    @JsonIgnore
    public boolean isLeaf() {
        return field != null;
    }

    /** 右侧是另一语义字段的键，不是 SQL 表达式或用户输入的字面值。 */
    @JsonIgnore
    public boolean comparesFields() {
        return "eq_field".equals(op)
                || "ne_field".equals(op)
                || "lt_field".equals(op)
                || "gt_field".equals(op)
                || "lte_field".equals(op)
                || "gte_field".equals(op);
    }

    /** Every leaf in the tree, depth first. */
    public List<FilterNode> leaves() {
        if (isLeaf()) {
            return List.of(this);
        }
        List<FilterNode> out = new java.util.ArrayList<>();
        for (FilterNode c : and != null ? and : or != null ? or : List.<FilterNode>of()) {
            out.addAll(c.leaves());
        }
        return out;
    }
}
