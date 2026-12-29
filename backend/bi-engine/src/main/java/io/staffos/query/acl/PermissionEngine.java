package io.staffos.query.acl;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.common.mask.MaskPattern;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.PhysicalTable;
import io.staffos.semantic.model.RowPolicy;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;

/**
 * One permission engine for compiled semantic queries, dataset previews and SQL submitted to the
 * gateway, so no path can see more than another. Rules: objects of domains the user cannot see are
 * denied; fields above the user's clearance are denied, or shown masked where the dataset says so;
 * the model's global row policies add predicates, and so do the dataset's own row rules; a user
 * without values for a policy attribute sees no rows (closed by default); admins bypass row
 * policies and row rules.
 */
public final class PermissionEngine {

    private final DatasetPolicies policies;

    /** An engine without dataset permissions: only the model's global policies apply. */
    public PermissionEngine() {
        this(DatasetPolicies.NONE);
    }

    /**
     * An engine that also applies each dataset's own permissions.
     *
     * @param policies where dataset permissions are read
     */
    public PermissionEngine(DatasetPolicies policies) {
        this.policies = policies;
    }

    /** Denies access when the domain is not visible. */
    public void requireDomain(SemanticModel model, String domain, Scope scope, String what) {
        if (!SemanticSearch.visible(model, domain, scope)) {
            throw new BiException(
                    ErrorCode.PERMISSION_DENIED, "No access to " + what, Map.of("object", what));
        }
    }

    /**
     * Denies access when the field is above the user's clearance, also when it could be shown masked:
     * a masked field cannot be filtered, sorted or computed on.
     */
    public void requireField(Dataset ds, DatasetField f, Scope scope) {
        if (f.sensitivity() <= scope.clearance()) {
            return;
        }
        if (maskFor(ds, f, scope) != null) {
            throw new BiException(
                    ErrorCode.PERMISSION_DENIED,
                    "该字段已脱敏，仅可展示，不能用于筛选、排序或计算。",
                    Map.of("masked", true));
        }
        throw denied();
    }

    /**
     * How a field may be shown to the user.
     *
     * @return null when the user may read it, the mask when it is shown masked
     * @throws BiException when the user may not read it at all
     */
    public @Nullable MaskPattern access(Dataset ds, DatasetField f, Scope scope) {
        if (f.sensitivity() <= scope.clearance()) {
            return null;
        }
        MaskPattern mask = maskFor(ds, f, scope);
        if (mask == null) {
            throw denied();
        }
        return mask;
    }

    /**
     * The masked fields of a dataset for this user, by field key; fields above clearance without a
     * mask are left out.
     */
    public Map<String, MaskPattern> masks(Dataset ds, Scope scope) {
        Map<String, MaskPattern> out = new LinkedHashMap<>();
        for (DatasetField f : ds.fields()) {
            if (f.sensitivity() > scope.clearance()) {
                MaskPattern m = maskFor(ds, f, scope);
                if (m != null) {
                    out.put(f.key(), m);
                }
            }
        }
        return out;
    }

    /** Whether a field can be shown masked at all: text dimensions and identifiers. */
    public static boolean maskable(DatasetField f) {
        if (f.semanticType() != SemanticType.DIMENSION
                && f.semanticType() != SemanticType.IDENTIFIER) {
            return false;
        }
        String t = f.dataType().toLowerCase(Locale.ROOT);
        return t.contains("char") || t.contains("text") || t.contains("string");
    }

    private @Nullable MaskPattern maskFor(Dataset ds, DatasetField f, Scope scope) {
        if (!maskable(f)) {
            return null;
        }
        return policies.find(scope.tenant(), ds.key()).flatMap(p -> p.mask(f.key())).orElse(null);
    }

    private static BiException denied() {
        return new BiException(ErrorCode.PERMISSION_DENIED, "当前账号没有查看该指标或字段的权限，请选择其他指标或联系数据管理员。");
    }

    /** Row filters that apply to a dataset for this user, all of which must hold. */
    public List<RowFilter> rowFilters(SemanticModel model, Dataset ds, Scope scope) {
        List<RowFilter> out = new ArrayList<>();
        if (scope.isAdmin()) {
            return out;
        }
        for (RowPolicy p : model.rowPolicies()) {
            Optional<DatasetField> f = ds.fieldForDimension(p.dimension());
            f.ifPresent(field -> out.add(new RowFilter.In(field, scope.attribute(p.attribute()))));
        }
        out.addAll(datasetFilters(ds, scope));
        return out;
    }

    /** 业务事件是不可拆分的文本证据。事件范围必须完整落在调用者可见范围内。 */
    public boolean allowsEvent(
            SemanticModel model, String metric, Scope scope, Map<String, List<String>> eventScope) {
        var sources = model.datasetsOf(metric);
        if (sources.isEmpty()
                || model.metric(metric)
                        .filter(m -> SemanticSearch.queryable(model, m, scope))
                        .isEmpty()) {
            return false;
        }
        for (String key : sources) {
            var ds = model.dataset(key).orElseThrow();
            for (String dim : eventScope.keySet()) {
                var field = ds.fieldForDimension(dim);
                if (field.isEmpty()
                        || field.get().sensitivity() > scope.clearance()
                        || model.dimension(dim)
                                .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                                .isEmpty()) {
                    return false;
                }
            }
            for (RowFilter filter : rowFilters(model, ds, scope)) {
                if (filter instanceof RowFilter.In in && !covers(in, eventScope)) {
                    return false;
                }
                if (filter instanceof RowFilter.AnyOf any
                        && any.branches().stream()
                                .noneMatch(branch ->
                                        branch.stream().allMatch(in -> covers(in, eventScope)))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean covers(RowFilter.In rule, Map<String, List<String>> eventScope) {
        String dim = rule.field().dimension();
        if (dim == null) {
            return false;
        }
        var values = eventScope.get(dim);
        if (values == null || values.isEmpty() || rule.values().isEmpty()) {
            return false;
        }
        // 数据库比较文本可能不分大小写，排除条件按更严的方式判断
        return rule.exclude()
                ? values.stream()
                        .noneMatch(v ->
                                rule.values().stream()
                                        .anyMatch(x -> x.strip().equalsIgnoreCase(v.strip())))
                : rule.values().containsAll(values);
    }

    /** The filters of the dataset's own row rules for this user (without the global policies). */
    public List<RowFilter> datasetFilters(Dataset ds, Scope scope) {
        if (scope.isAdmin()) {
            return List.of();
        }
        DatasetPolicy policy = policies.find(scope.tenant(), ds.key()).orElse(DatasetPolicy.OPEN);
        if (!policy.rowsEnabled() || policy.exempt().includes(scope)) {
            return List.of();
        }
        List<RowFilter> out = new ArrayList<>(granted(ds, policy, scope));
        for (DatasetPolicy.RowRule rule : matched(policy, DatasetPolicy.RuleMode.RESTRICT, scope)) {
            List<RowFilter.In> conditions = branch(ds, rule, scope);
            if (conditions == null) {
                return List.of(new RowFilter.AnyOf(List.of()));
            }
            out.addAll(conditions);
        }
        return out;
    }

    private static List<DatasetPolicy.RowRule> matched(
            DatasetPolicy policy, DatasetPolicy.RuleMode mode, Scope scope) {
        return policy.rules().stream()
                .filter(r -> r.mode() == mode && r.targets().includes(scope))
                .toList();
    }

    /** 放行规则给出的范围：命中的规则取并集。限制规则不算命中。 */
    private static List<RowFilter> granted(Dataset ds, DatasetPolicy policy, Scope scope) {
        List<DatasetPolicy.RowRule> matched = matched(policy, DatasetPolicy.RuleMode.GRANT, scope);
        if (matched.isEmpty()) {
            return policy.unmatched() == DatasetPolicy.Unmatched.ALL
                    ? List.of()
                    : List.of(new RowFilter.AnyOf(List.of()));
        }
        List<List<RowFilter.In>> branches = new ArrayList<>();
        for (DatasetPolicy.RowRule rule : matched) {
            List<RowFilter.In> branch = branch(ds, rule, scope);
            if (branch == null) {
                continue;
            }
            if (branch.isEmpty()) {
                return List.of();
            }
            branches.add(branch);
        }
        return List.of(new RowFilter.AnyOf(branches));
    }

    /** The conditions of one rule, or null when the rule cannot hold for this user. */
    private static @Nullable List<RowFilter.In> branch(
            Dataset ds, DatasetPolicy.RowRule rule, Scope scope) {
        List<RowFilter.In> out = new ArrayList<>();
        for (DatasetPolicy.RowCondition c : rule.conditions()) {
            Optional<DatasetField> f = ds.field(c.field());
            List<String> named = c.named(scope);
            if (f.isEmpty() || named.isEmpty()) {
                return null;
            }
            out.add(new RowFilter.In(f.get(), named, c.excludes()));
        }
        return out;
    }

    /**
     * Row predicate templates for a physical table, rendered with escaped literals. The gateway wraps
     * the table in a view with these predicates. Row rules of datasets built on the table apply too,
     * when their fields are columns of the table itself.
     */
    public List<String> tablePredicates(SemanticModel model, PhysicalTable table, Scope scope) {
        List<String> out = new ArrayList<>();
        if (scope.isAdmin()) {
            return out;
        }
        for (RowPolicy p : model.rowPolicies()) {
            String template = table.rowPolicies().get(p.attribute());
            if (template == null) {
                continue;
            }
            List<String> values = scope.attribute(p.attribute());
            if (values.isEmpty()) {
                out.add("1 = 0");
            } else {
                out.add("(" + template.replace(":values", literals(values)) + ")");
            }
        }
        for (Dataset ds : model.datasets()) {
            if (ds.dataSource().equals(table.dataSource()) && ds.readsBase(table.name())) {
                for (RowFilter f : datasetFilters(ds, scope)) {
                    out.add(tablePredicate(ds, table, f));
                }
            }
        }
        return out;
    }

    private static String tablePredicate(Dataset ds, PhysicalTable table, RowFilter filter) {
        if (filter instanceof RowFilter.In in) {
            return column(ds, table, in);
        }
        RowFilter.AnyOf any = (RowFilter.AnyOf) filter;
        if (any.branches().isEmpty()) {
            return "1 = 0";
        }
        StringJoiner or = new StringJoiner(" OR ", "(", ")");
        for (List<RowFilter.In> branch : any.branches()) {
            StringJoiner and = new StringJoiner(" AND ", "(", ")");
            for (RowFilter.In in : branch) {
                and.add(column(ds, table, in));
            }
            or.add(and.toString());
        }
        return or.toString();
    }

    private static String column(Dataset ds, PhysicalTable table, RowFilter.In in) {
        DatasetField f = in.field();
        String col = f.expr().substring(f.expr().indexOf('.') + 1);
        boolean own =
                f.alias().equals(ds.baseAlias())
                        && table.columns().stream().anyMatch(c -> c.name().equalsIgnoreCase(col));
        if (!own) {
            throw new BiException(
                    ErrorCode.PERMISSION_DENIED,
                    "Table "
                            + table.name()
                            + " is restricted by the row permissions of dataset "
                            + ds.key()
                            + "; query it through the dataset",
                    Map.of("table", table.name(), "dataset", ds.key()));
        }
        return in.values().isEmpty()
                ? "1 = 0"
                : col + in.operator() + "(" + literals(in.values()) + ")";
    }

    private static String literals(List<String> values) {
        StringJoiner lits = new StringJoiner(", ");
        for (String v : values) {
            lits.add("'" + v.replace("'", "''") + "'");
        }
        return lits.toString();
    }

    /** Hash of everything that decides what this user may see under this model version. */
    public String fingerprint(SemanticModel model, Scope scope) {
        if (model.datasets().size() == 1) {
            var ds = model.datasets().iterator().next();
            if (ds.questionFile()) {
                return fileAccess(ds.key(), scope);
            }
        }
        return Hashing.shortSha256(
                scope.permissionFingerprint()
                        + "|"
                        + model.rowPolicies()
                        + "|"
                        + policies.revision(scope.tenant()));
    }

    /** 私人文件没有企业行规则，回放绑定到不可变文件、本人和当时的完整授权范围。 */
    public static String fileAccess(String key, Scope scope) {
        return Hashing.sha256(key + "|" + scope.userId() + "|" + scope.permissionFingerprint());
    }
}
