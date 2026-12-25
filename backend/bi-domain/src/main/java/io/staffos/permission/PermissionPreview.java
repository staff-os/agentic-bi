package io.staffos.permission;

import io.staffos.common.Scope;
import io.staffos.common.directory.UserProfile;
import io.staffos.common.mask.MaskPattern;
import io.staffos.datasource.TablePreview;
import io.staffos.modeling.ModelingService;
import io.staffos.query.QueryService;
import io.staffos.query.acl.DatasetPolicy;
import io.staffos.query.acl.DatasetPolicy.RowCondition;
import io.staffos.query.acl.DatasetPolicy.RowRule;
import io.staffos.query.acl.DatasetPolicy.RuleMode;
import io.staffos.query.acl.DatasetPolicy.Targets;
import io.staffos.query.acl.ExportGuard;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.RowPolicy;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** What one user sees of a dataset: the reasons, and the data itself. */
public final class PermissionPreview {

    private final PermissionService admin;
    private final PermissionDirectory directory;
    private final PermissionEngine engine;
    private final SemanticRepository semantics;
    private final QueryService queries;
    private final ModelingService modeling;
    private final JsonMapper json = JsonMapper.builder().build();

    public PermissionPreview(
            PermissionService admin,
            PermissionDirectory directory,
            PermissionEngine engine,
            SemanticRepository semantics,
            QueryService queries,
            ModelingService modeling) {
        this.admin = admin;
        this.directory = directory;
        this.engine = engine;
        this.semantics = semantics;
        this.queries = queries;
        this.modeling = modeling;
    }

    /**
     * One reason in the row part of an explanation.
     *
     * @param kind admin, global, disabled, exempt, rule, unmatched
     * @param text the reason in words
     * @param restricts whether it limits the rows
     */
    public record RowExplanation(String kind, String text, boolean restricts) {}

    /**
     * How one field is shown to the user.
     *
     * @param field field key
     * @param label field label
     * @param sensitivity field sensitivity
     * @param access visible, masked or denied
     * @param mask how it is masked, when masked
     */
    public record ColumnExplanation(
            String field, String label, int sensitivity, String access, @Nullable String mask) {}

    /**
     * Why a user sees what they see of a dataset.
     *
     * @param user the user and where their permissions come from
     * @param dataset dataset key
     * @param datasetName dataset name
     * @param rows the row reasons, in the order they apply
     * @param columns each field's access
     * @param export 能否导出，以及可以导出的最高密级
     */
    public record PermissionExplanation(
            PermissionService.PermissionUser user,
            String dataset,
            String datasetName,
            List<RowExplanation> rows,
            List<ColumnExplanation> columns,
            String export) {}

    /**
     * A preview request.
     *
     * @param user the user to preview as
     * @param dataset dataset key
     * @param metric metric to compute, for a query preview
     * @param dimension dimension to group by, optional
     */
    public record PreviewRequest(
            @Nullable String user,
            @Nullable String dataset,
            @Nullable String metric,
            @Nullable String dimension) {}

    public PermissionExplanation explain(Scope s, String userId, String key) {
        PermissionService.requireAdmin(s);
        SemanticModel m = semantics.current(s);
        Dataset ds = PermissionService.dataset(m, key);
        UserProfile p = admin.profile(s.tenant(), userId);
        PermissionService.PermissionUser user = admin.user(s, userId);
        Scope eff = directory.resolve(p.scope());
        return new PermissionExplanation(
                user, ds.key(), ds.name(), rows(m, ds, eff), columns(m, ds, eff), export(ds, eff));
    }

    private String export(Dataset ds, Scope eff) {
        if (!new ExportGuard(directory, semantics).allowed(eff)) {
            return "没有导出权限";
        }
        Integer level = directory.exports(eff.tenant()).levels().get(ds.key());
        return level == null ? "可以导出能看到的数据" : "可以导出密级不高于 " + level + " 的字段";
    }

    private List<RowExplanation> rows(SemanticModel m, Dataset ds, Scope eff) {
        List<RowExplanation> out = new ArrayList<>();
        if (eff.isAdmin()) {
            out.add(new RowExplanation("admin", "平台管理员，不受行权限限制", false));
            return out;
        }
        for (RowPolicy rp : m.rowPolicies()) {
            Optional<DatasetField> f = ds.fieldForDimension(rp.dimension());
            if (f.isEmpty()) {
                continue;
            }
            List<String> vs = eff.attribute(rp.attribute());
            String label = PermissionService.label(m, f.get());
            out.add(
                    new RowExplanation(
                            "global",
                            vs.isEmpty()
                                    ? "全局策略：没有属性 " + rp.attribute() + "，看不到数据"
                                    : "全局策略：" + label + " 属于 " + String.join("、", vs),
                            true));
        }
        DatasetPolicy policy = directory.find(eff.tenant(), ds.key()).orElse(DatasetPolicy.OPEN);
        if (!policy.rowsEnabled()) {
            out.add(new RowExplanation("disabled", "数据集未开启行权限", false));
            return out;
        }
        if (policy.exempt().includes(eff)) {
            out.add(new RowExplanation("exempt", "在白名单中，不受数据集行权限限制", false));
            return out;
        }
        Map<String, String> groupNames = admin.groupNames(eff.tenant());
        List<RowRule> matched =
                policy.rules().stream().filter(r -> r.targets().includes(eff)).toList();
        long grants = matched.stream().filter(r -> r.mode() == RuleMode.GRANT).count();
        if (grants == 0) {
            boolean all = policy.unmatched() == DatasetPolicy.Unmatched.ALL;
            String none = matched.isEmpty() ? "没有命中任何规则：" : "没有命中放行规则：";
            out.add(new RowExplanation("unmatched", none + (all ? "看到全部数据" : "看不到数据"), !all));
        }
        for (RowRule r : matched) {
            out.add(
                    new RowExplanation(
                            "rule",
                            (r.mode() == RuleMode.RESTRICT ? "命中限制规则「" : "命中规则「")
                                    + r.name()
                                    + "」（"
                                    + why(r.targets(), eff, groupNames)
                                    + "）："
                                    + conditions(m, ds, r, eff),
                            true));
        }
        if (grants > 1) {
            out.add(new RowExplanation("union", "命中多条规则，看到的是各规则数据的并集", false));
        }
        if (matched.size() > grants) {
            out.add(new RowExplanation("restrict", "限制规则在以上范围内逐条收窄，必须全部满足", false));
        }
        return out;
    }

    private static String why(Targets t, Scope eff, Map<String, String> groupNames) {
        if (t.users().contains(eff.userId())) {
            return "点名适用";
        }
        for (String g : t.groups()) {
            if (eff.inGroup(g)) {
                return "用户组 " + groupNames.getOrDefault(g, g);
            }
        }
        return "适用全员";
    }

    private static String conditions(SemanticModel m, Dataset ds, RowRule r, Scope eff) {
        String broken = r.mode() == RuleMode.RESTRICT ? "因此看不到数据" : "此规则不生效";
        List<String> parts = new ArrayList<>();
        for (RowCondition c : r.conditions()) {
            Optional<DatasetField> f = ds.field(c.field());
            if (f.isEmpty()) {
                return "字段 " + c.field() + " 已不存在，" + broken;
            }
            String label = PermissionService.label(m, f.get());
            String attr = c.attribute();
            String equal = c.excludes() ? " 不等于用户属性 " : " 等于用户属性 ";
            List<String> vs = c.named(eff);
            if (attr != null && vs.isEmpty()) {
                return label + equal + attr + "，但该用户没有这个属性，" + broken;
            }
            parts.add(
                    attr == null
                            ? label + (c.excludes() ? " 不属于 " : " 属于 ") + String.join("、", vs)
                            : label + equal + attr + "（" + String.join("、", vs) + "）");
        }
        return String.join("，并且 ", parts);
    }

    private List<ColumnExplanation> columns(SemanticModel m, Dataset ds, Scope eff) {
        Map<String, MaskPattern> masks = engine.masks(ds, eff);
        List<ColumnExplanation> out = new ArrayList<>();
        for (DatasetField f : ds.fields()) {
            String access = "visible";
            MaskPattern mask = null;
            if (f.sensitivity() > eff.clearance()) {
                mask = masks.get(f.key());
                access = mask == null ? "denied" : "masked";
            }
            out.add(
                    new ColumnExplanation(
                            f.key(),
                            PermissionService.label(m, f),
                            f.sensitivity(),
                            access,
                            mask == null ? null : mask.label()));
        }
        return out;
    }

    /** Computes a metric of the dataset, optionally by one dimension, as the user would. */
    public QueryResult query(Scope s, PreviewRequest r) {
        PermissionService.requireAdmin(s);
        SemanticModel m = semantics.current(s);
        Dataset ds = PermissionService.dataset(m, required(r.dataset(), "dataset", "数据集"));
        String metric = required(r.metric(), "metric", "指标");
        boolean onDataset =
                m.metric(metric)
                        .map(mt -> mt.defaultCaliber())
                        .flatMap(c -> c == null ? Optional.empty() : m.caliber(c))
                        .map(MetricCaliber::dataset)
                        .filter(ds.key()::equals)
                        .isPresent();
        if (!onDataset) {
            throw PermissionRules.invalid("metric", "指标 " + metric + " 不是基于这个数据集计算的");
        }
        ObjectNode q = json.createObjectNode();
        q.put("version", "semq/v1");
        q.putArray("metrics").add(metric);
        String dim = r.dimension();
        if (dim != null && !dim.isBlank()) {
            if (ds.fieldForDimension(dim).isEmpty()) {
                throw PermissionRules.invalid("dimension", "数据集中没有维度 " + dim);
            }
            q.putArray("dimensions").add(dim);
        }
        ObjectNode range = q.putObject("time").putObject("range");
        range.put("relative", "last_n_days");
        range.put("n", 30);
        q.putObject("options").put("cache", "bypass");
        return queries.execute(queries.parser().parse(q), as(s, r));
    }

    /** The first rows of the dataset as the user would see them. */
    public TablePreview rows(Scope s, PreviewRequest r) {
        PermissionService.requireAdmin(s);
        String key = required(r.dataset(), "dataset", "数据集");
        PermissionService.dataset(semantics.current(s), key);
        return modeling.rows(s.tenant(), key, as(s, r));
    }

    private Scope as(Scope s, PreviewRequest r) {
        UserProfile p = admin.profile(s.tenant(), required(r.user(), "user", "用户"));
        return directory.resolve(p.scope());
    }

    private static String required(@Nullable String v, String field, String what) {
        if (v == null || v.isBlank()) {
            throw PermissionRules.invalid(field, "请选择" + what);
        }
        return v.strip();
    }
}
