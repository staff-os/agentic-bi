package io.staffos.query.acl;

import io.staffos.common.Copies;
import io.staffos.common.Scope;
import io.staffos.common.mask.MaskPattern;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The data permissions of one dataset: row rules on top of the model's global row policies, and how
 * fields above a user's clearance are shown.
 *
 * @param rowsEnabled whether the row rules apply
 * @param unmatched what users that no rule targets see
 * @param exempt users and groups the row rules do not restrict
 * @param rules row rules; a user sees the union of the rows of every granting rule that targets
 *     them, narrowed by every restricting rule that does
 * @param columns fields shown masked, instead of denied, to users below their sensitivity
 * @param exportLevel 可以导出的最高字段密级，空表示不限制
 */
public record DatasetPolicy(
        boolean rowsEnabled,
        Unmatched unmatched,
        Targets exempt,
        List<RowRule> rules,
        List<ColumnMask> columns,
        @Nullable Integer exportLevel) {

    /** A policy that changes nothing. */
    public static final DatasetPolicy OPEN =
            new DatasetPolicy(false, Unmatched.NONE, Targets.NOBODY, List.of(), List.of());

    /** 不限制导出密级的设置。 */
    public DatasetPolicy(
            boolean rowsEnabled,
            Unmatched unmatched,
            Targets exempt,
            List<RowRule> rules,
            List<ColumnMask> columns) {
        this(rowsEnabled, unmatched, exempt, rules, columns, null);
    }

    public DatasetPolicy {
        unmatched = unmatched == null ? Unmatched.NONE : unmatched;
        exempt = exempt == null ? Targets.NOBODY : exempt;
        rules = Copies.list(rules);
        columns = Copies.list(columns);
    }

    /** The mask of a field, if it is shown masked. */
    public Optional<MaskPattern> mask(String field) {
        return columns.stream()
                .filter(c -> c.field().equals(field))
                .map(ColumnMask::mask)
                .findFirst();
    }

    /** What users that no rule targets see. */
    public enum Unmatched {
        /** No rows. */
        NONE("none"),
        /** All rows the global policies allow. */
        ALL("all");

        private final String code;

        Unmatched(String code) {
            this.code = code;
        }

        public String code() {
            return code;
        }

        /** The value with this code, or null. */
        public static @Nullable Unmatched of(@Nullable String code) {
            for (Unmatched u : values()) {
                if (u.code.equals(code)) {
                    return u;
                }
            }
            return null;
        }
    }

    /**
     * Who something applies to.
     *
     * @param everyone everyone in the tenant
     * @param users user ids
     * @param groups user group ids
     */
    public record Targets(boolean everyone, List<String> users, List<String> groups) {
        /** Nobody. */
        public static final Targets NOBODY = new Targets(false, List.of(), List.of());

        public Targets {
            users = Copies.list(users);
            groups = Copies.list(groups);
        }

        /** Whether the user is one of the targets. */
        public boolean includes(Scope scope) {
            return everyone
                    || users.contains(scope.userId())
                    || groups.stream().anyMatch(scope::inGroup);
        }

        /** Whether nobody is targeted. */
        public boolean none() {
            return !everyone && users.isEmpty() && groups.isEmpty();
        }
    }

    /**
     * A row rule: its targets see the rows that meet every condition, or only those rows when the
     * rule restricts.
     *
     * @param id stable id within the dataset
     * @param name display name
     * @param targets who the rule applies to
     * @param conditions conditions, all of which must hold
     * @param mode 放行还是限制，空表示放行
     */
    public record RowRule(
            String id, String name, Targets targets, List<RowCondition> conditions, RuleMode mode) {
        /** 放行规则。 */
        public RowRule(String id, String name, Targets targets, List<RowCondition> conditions) {
            this(id, name, targets, conditions, RuleMode.GRANT);
        }

        public RowRule {
            mode = mode == null ? RuleMode.GRANT : mode;
            id = id == null ? "" : id;
            name = name == null ? "" : name;
            targets = targets == null ? Targets.NOBODY : targets;
            conditions = Copies.list(conditions);
        }
    }

    /** 规则之间的组合方式。 */
    public enum RuleMode {
        /** 放行：命中的各条规则取并集。 */
        GRANT,
        /** 限制：命中的每一条都必须满足，不能单独放行数据。 */
        RESTRICT
    }

    /**
     * A condition on one dataset field: its value is one of the fixed values, or one of the user's
     * values of an attribute. An excluding condition holds for every other value.
     *
     * @param field dataset field key
     * @param values fixed values, or null when the condition uses an attribute
     * @param attribute user attribute name, or null when the condition uses fixed values
     * @param excluded 为 true 时取值不在其中才满足，空表示 false
     */
    public record RowCondition(
            String field,
            @Nullable List<String> values,
            @Nullable String attribute,
            @Nullable Boolean excluded) {
        /** 取值在其中才满足的条件。 */
        public RowCondition(
                String field, @Nullable List<String> values, @Nullable String attribute) {
            this(field, values, attribute, null);
        }

        public RowCondition {
            values = values == null ? null : List.copyOf(values);
        }

        /** 是否为排除条件。 */
        public boolean excludes() {
            return Boolean.TRUE.equals(excluded);
        }

        /** The values the condition names for this user, allowed or excluded. */
        public List<String> named(Scope scope) {
            String attr = attribute;
            if (attr != null) {
                return scope.attribute(attr);
            }
            List<String> fixed = values;
            return fixed == null ? List.of() : fixed;
        }
    }

    /**
     * A field shown masked to users below its sensitivity.
     *
     * @param field dataset field key
     * @param mask how values are masked
     */
    public record ColumnMask(String field, MaskPattern mask) {}
}
