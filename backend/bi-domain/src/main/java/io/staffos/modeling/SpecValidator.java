package io.staffos.modeling;

import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.freshness.FreshnessRule;
import io.staffos.modeling.DatasetSpec.AggSpec;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.FilterSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Checks a draft before it is published: structure, identifiers, that tables and columns still
 * exist, metric definitions, ownership of global keys, and what removing things would break. Every
 * issue names where it is so the editor can point at it.
 */
public final class SpecValidator {
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]{0,62}");
    private static final Pattern DATASET_KEY = Pattern.compile("[a-z][a-z0-9_]{1,39}");
    private static final Pattern ALIAS = Pattern.compile("[a-z][a-z0-9_]{0,15}");
    private static final Map<String, int[]> OPS =
            Map.ofEntries(
                    Map.entry("eq", new int[] {1, 1}),
                    Map.entry("ne", new int[] {1, 1}),
                    Map.entry("gt", new int[] {1, 1}),
                    Map.entry("gte", new int[] {1, 1}),
                    Map.entry("lt", new int[] {1, 1}),
                    Map.entry("lte", new int[] {1, 1}),
                    Map.entry("like", new int[] {1, 1}),
                    Map.entry("between", new int[] {2, 2}),
                    Map.entry("in", new int[] {1, 1000}),
                    Map.entry("not_in", new int[] {1, 1000}),
                    Map.entry("is_null", new int[] {0, 0}));
    private static final int MAX_NAME = 64;

    /** How a use in another tenant is described. */
    private static final String HIDDEN = "其他租户的内容";

    private SpecValidator() {}

    /**
     * Validates a draft.
     *
     * @param spec the draft
     * @param previous what is published now, or null
     * @param model the current semantic layer as the tenant sees it
     * @param type the data source's type
     * @param tables the data source's synced tables
     */
    public static List<Issue> validate(
            DatasetSpec spec,
            @Nullable DatasetSpec previous,
            SemanticModel model,
            DataSourceType type,
            List<TableMeta> tables) {
        return validate(spec, previous, model, type, tables, null);
    }

    /**
     * Validates a draft, optionally supplying the inspected column metadata of a SQL base query.
     *
     * @param spec the draft
     * @param previous what is published now, or null
     * @param model the current semantic layer
     * @param type the data source's type
     * @param tables the data source's synced tables
     * @param sqlBaseMeta inspected columns of {@code spec.base().sql()}, or null
     */
    public static List<Issue> validate(
            DatasetSpec spec,
            @Nullable DatasetSpec previous,
            SemanticModel model,
            DataSourceType type,
            List<TableMeta> tables,
            @Nullable TableMeta sqlBaseMeta) {
        List<Issue> out = new ArrayList<>();
        dataset(spec, model, out);
        Map<String, TableMeta> byAlias = tablesByAlias(spec, type, tables, sqlBaseMeta, out);
        freshness(spec, byAlias.get(spec.base().alias()), type, out);
        joins(spec, byAlias, out);
        fields(spec, model, byAlias, out);
        tableFilters(spec, out);
        SegmentChecks.check(spec, model, type, tables, out);
        names(spec, type, out);
        CalcChecks.check(spec, previous, SpecCompiler.dialect(type), out);
        dimensions(spec, previous, model, out);
        metrics(spec, previous, model, out);
        if (previous != null) {
            out.addAll(removals(spec, previous, model));
        }
        return out;
    }

    /** Keys become column names of the results, which some databases refuse for their keywords. */
    private static void names(DatasetSpec spec, DataSourceType type, List<Issue> out) {
        for (FieldSpec f : spec.fields()) {
            if (f.hidden()) {
                continue;
            }
            for (String key : java.util.Arrays.asList(f.key(), f.dimension())) {
                if (key != null && FieldInference.reserved(key, type)) {
                    out.add(Issue.error("field:" + f.key(), reservedText(key, type)));
                    break;
                }
            }
        }
        for (MetricSpec m : spec.metrics()) {
            if (FieldInference.reserved(m.key(), type)) {
                out.add(Issue.error("metric:" + m.key(), reservedText(m.key(), type)));
            }
        }
    }

    private static String reservedText(String key, DataSourceType type) {
        return "标识 " + key + " 是 " + type.label() + " 的保留字，请换一个标识";
    }

    private static void dataset(DatasetSpec spec, SemanticModel model, List<Issue> out) {
        if (!DATASET_KEY.matcher(spec.key()).matches()) {
            out.add(Issue.error("dataset", "标识只能使用小写字母、数字和下划线，以字母开头，2–40 个字符"));
        }
        if (spec.name().isBlank() || spec.name().length() > MAX_NAME) {
            out.add(Issue.error("dataset", "显示名称不能为空，最多 64 个字符"));
        }
        if (model.domain(spec.domain()).isEmpty()) {
            out.add(Issue.error("dataset", "业务域 " + spec.domain() + " 不存在"));
        }
        String time = spec.timeField();
        if (time == null || time.isBlank()) {
            out.add(Issue.error("dataset", "请选择主时间字段：指标按时间范围计算，没有时间字段无法提问"));
        } else {
            Optional<FieldSpec> f = spec.field(time);
            if (f.isEmpty() || f.get().role() != SemanticType.TIME) {
                out.add(Issue.error("field:" + time, "主时间字段必须是角色为“时间”的字段"));
            }
        }
        if (spec.fields().stream().noneMatch(f -> !f.hidden())) {
            out.add(Issue.error("dataset", "至少要有一个未隐藏的字段"));
        }
        String sla = spec.freshnessSla().strip();
        String problem = FreshnessRule.problem(sla);
        if (problem != null) {
            String text =
                    sla.startsWith("H+")
                            ? problem
                            : "更新时效的格式应为「T+N HH:MM」，N 为 0–7，例如 T+1 06:00；按小时更新时为「H+N」，例如 H+2";
            out.add(Issue.error("freshness", text));
        }
        if (spec.metrics().isEmpty()) {
            out.add(Issue.warning("dataset", "还没有指标。发布后数据集可以预览，但无法在问数中提问"));
        }
    }

    /** The column a rule looks at exists, and holds hours when the rule is hourly. */
    private static void freshness(
            DatasetSpec spec, @Nullable TableMeta base, DataSourceType type, List<Issue> out) {
        if (FreshnessRule.problem(spec.freshnessSla()) != null) {
            return;
        }
        FreshnessRule rule = FreshnessRule.parse(spec.freshnessSla()).orElse(null);
        if (rule == null) {
            return;
        }
        String column = rule.column();
        if (column != null && base != null && !hasColumn(base, column)) {
            out.add(Issue.error("freshness", "主表没有分区列 " + column));
        }
        String checked =
                column != null
                        ? column
                        : spec.field(String.valueOf(spec.timeField()))
                                .map(FieldSpec::column)
                                .orElse(null);
        if (rule.hours() != null
                && base != null
                && base.columns().stream()
                        .anyMatch(c ->
                                c.name().equalsIgnoreCase(checked)
                                        && dateOnly(c.dataType(), type))) {
            out.add(Issue.error("freshness", "列 " + checked + " 只到日期，不能按小时检查。请选择精确到小时的分区列"));
        }
    }

    private static boolean dateOnly(String dataType, DataSourceType type) {
        if (type.protocol() == DataSourceType.Protocol.ORACLE) {
            return false;
        }
        return "date".equalsIgnoreCase(dataType) || "date32".equalsIgnoreCase(dataType);
    }

    private static Map<String, TableMeta> tablesByAlias(
            DatasetSpec spec,
            DataSourceType type,
            List<TableMeta> tables,
            @Nullable TableMeta sqlBaseMeta,
            List<Issue> out) {
        Map<String, TableMeta> byAlias = new java.util.LinkedHashMap<>();
        Set<String> aliases = new HashSet<>();
        for (String alias : spec.aliases()) {
            boolean isBase = alias.equals(spec.base().alias());
            String target = isBase ? "dataset" : "join:" + alias;
            if (!ALIAS.matcher(alias).matches()) {
                out.add(Issue.error(target, "别名 " + alias + " 只能是小写字母开头的字母、数字、下划线"));
            }
            if (!aliases.add(alias)) {
                out.add(Issue.error(target, "别名 " + alias + " 重复"));
                continue;
            }
            if (isBase && spec.base().customSql()) {
                if (sqlBaseMeta != null) {
                    byAlias.put(alias, sqlBaseMeta);
                }
                continue;
            }
            String table = spec.tableOf(alias).orElseThrow();
            if (!safeTable(table, type)) {
                out.add(Issue.error(target, "表名 " + table + " 含有平台暂不支持的字符或大小写"));
                continue;
            }
            Optional<TableMeta> meta =
                    tables.stream().filter(t -> t.name().equalsIgnoreCase(table)).findFirst();
            if (meta.isEmpty()) {
                out.add(Issue.error(target, "表 " + table + " 不在最近一次同步的元数据中，请先在数据源中同步"));
            } else {
                byAlias.put(alias, meta.get());
            }
        }
        return byAlias;
    }

    private static void joins(DatasetSpec spec, Map<String, TableMeta> byAlias, List<Issue> out) {
        Map<String, JoinSpec> byJoinAlias = new java.util.LinkedHashMap<>();
        for (JoinSpec j : spec.joins()) {
            byJoinAlias.put(j.alias(), j);
        }
        for (JoinSpec j : spec.joins()) {
            String target = "join:" + j.alias();
            if (j.cardinality() == Cardinality.ONE_TO_MANY) {
                out.add(Issue.error(target, "一对多关联会让主表的行重复、指标被放大。请把 " + j.table() + " 建成单独的数据集"));
            }
            if (j.keys().isEmpty()) {
                out.add(Issue.error(target, "请至少设置一对关联键"));
            }
            String leftAlias = spec.base().alias();
            String parentAlias = j.parentAlias();
            if (parentAlias != null) {
                if (parentAlias.equals(j.alias())) {
                    out.add(Issue.error(target, "关联表不能以自身作为上级关联表"));
                } else if (!parentAlias.equals(spec.base().alias())) {
                    JoinSpec parent = byJoinAlias.get(parentAlias);
                    if (parent == null) {
                        out.add(Issue.error(target, "上级关联表别名 " + parentAlias + " 不存在"));
                    } else {
                        String grandParent = parent.parentAlias();
                        if (grandParent != null && !grandParent.equals(spec.base().alias())) {
                            out.add(Issue.error(target, "受控雪花维表关联最多支持 2 级，不支持更深层级关联"));
                        } else {
                            leftAlias = parent.alias();
                        }
                    }
                }
            }
            TableMeta left = byAlias.get(leftAlias);
            TableMeta lookup = byAlias.get(j.alias());
            for (KeyPair k : j.keys()) {
                if (left != null && !hasColumn(left, k.baseColumn())) {
                    out.add(Issue.error(target, "关联左侧表（" + leftAlias + "）没有列 " + k.baseColumn()));
                }
                if (lookup != null && !hasColumn(lookup, k.lookupColumn())) {
                    out.add(Issue.error(target, j.table() + " 没有列 " + k.lookupColumn()));
                }
            }
        }
    }

    private static void tableFilters(DatasetSpec spec, List<Issue> out) {
        validateTableFilters(spec, spec.base().alias(), spec.baseFilters(), "dataset", out);
        for (JoinSpec j : spec.joins()) {
            validateTableFilters(spec, j.alias(), j.filters(), "join:" + j.alias(), out);
        }
    }

    private static void validateTableFilters(
            DatasetSpec spec,
            String alias,
            List<FilterSpec> filters,
            String target,
            List<Issue> out) {
        for (FilterSpec flt : filters) {
            Optional<FieldSpec> f = spec.field(flt.field());
            if (f.isEmpty()) {
                out.add(Issue.error(target, "默认过滤引用的字段 " + flt.field() + " 不存在"));
                continue;
            }
            if (f.get().calculated()) {
                out.add(Issue.error(target, "默认过滤不能引用计算字段 " + flt.field()));
                continue;
            }
            if (!alias.equals(f.get().alias())) {
                out.add(Issue.error(target, "默认过滤只能引用本表的字段，不能跨表引用 " + flt.field()));
                continue;
            }
            int[] bounds = OPS.get(flt.op());
            if (bounds == null) {
                out.add(Issue.error(target, "默认过滤不支持运算符 " + flt.op()));
                continue;
            }
            int n = flt.values().size();
            if (n < bounds[0] || n > bounds[1]) {
                out.add(Issue.error(target, "默认过滤条件 " + flt.field() + " 的取值数量不合法"));
            }
        }
    }

    private static void fields(
            DatasetSpec spec,
            SemanticModel model,
            Map<String, TableMeta> byAlias,
            List<Issue> out) {
        Set<String> keys = new HashSet<>();
        for (FieldSpec f : spec.fields()) {
            String target = "field:" + f.key();
            if (!KEY.matcher(f.key()).matches()) {
                out.add(Issue.error(target, "字段标识 " + f.key() + " 只能使用小写字母、数字和下划线"));
            }
            if (!keys.add(f.key())) {
                out.add(Issue.error(target, "字段标识 " + f.key() + " 重复"));
            }
            // Calculated fields have no column; CalcChecks checks their expression.
            if (!f.calculated()) {
                column(spec, f, byAlias, target, out);
            }
            if (f.sensitivity() < 0 || f.sensitivity() > 3) {
                out.add(Issue.error(target, "敏感级别只能是 0–3"));
            }
            if (f.name().isBlank() || f.name().length() > MAX_NAME) {
                out.add(Issue.error(target, "显示名称不能为空，最多 64 个字符"));
            }
            String dim = f.dimension();
            if (f.role() == SemanticType.DIMENSION && !f.hidden()) {
                if (dim == null) {
                    out.add(Issue.error(target, "维度字段需要绑定语义维度（复用已有维度或新建）"));
                } else if (spec.dimension(dim).isEmpty() && model.dimension(dim).isEmpty()) {
                    out.add(Issue.error(target, "绑定的维度 " + dim + " 不存在"));
                }
            }
            if (f.suspectedSensitive() && f.sensitivity() < 2) {
                out.add(
                        Issue.warning(
                                target,
                                "字段 " + f.name() + " 疑似个人信息，当前敏感级别为 " + f.sensitivity() + "，请确认"));
            }
        }
    }

    private static void column(
            DatasetSpec spec,
            FieldSpec f,
            Map<String, TableMeta> byAlias,
            String target,
            List<Issue> out) {
        if (!FieldInference.SAFE_COLUMN.matcher(f.column()).matches()) {
            out.add(Issue.error(target, "列名 " + f.column() + " 含有平台暂不支持的字符"));
        } else if (spec.tableOf(f.alias()).isEmpty()) {
            out.add(Issue.error(target, "字段所在的表 " + f.alias() + " 已不在数据集中"));
        } else {
            TableMeta t = byAlias.get(f.alias());
            if (t != null && !hasColumn(t, f.column())) {
                out.add(Issue.error(target, "表结构已变化：" + t.name() + " 已没有列 " + f.column()));
            }
        }
    }

    private static void dimensions(
            DatasetSpec spec,
            @Nullable DatasetSpec previous,
            SemanticModel model,
            List<Issue> out) {
        SemanticModel whole = model.unfiltered();
        Set<String> keys = new HashSet<>();
        for (DimensionSpec d : spec.dimensions()) {
            String target = "dimension:" + d.key();
            if (!KEY.matcher(d.key()).matches()) {
                out.add(Issue.error(target, "维度标识 " + d.key() + " 只能使用小写字母、数字和下划线"));
            }
            if (!keys.add(d.key())) {
                out.add(Issue.error(target, "维度标识 " + d.key() + " 重复"));
            }
            boolean ownedBefore = previous != null && previous.dimension(d.key()).isPresent();
            if (!ownedBefore
                    && model.dimension(d.key()).isEmpty()
                    && whole.has(Owned.DIMENSION, d.key())) {
                out.add(Issue.error(target, "维度标识 " + d.key() + " 已被占用，请换一个标识"));
            } else if (!ownedBefore && model.dimension(d.key()).isPresent()) {
                out.add(Issue.error(target, "维度标识 " + d.key() + " 已被其他数据集使用：请复用该维度，或换一个标识"));
            }
            if (d.name().isBlank()) {
                out.add(Issue.error(target, "维度名称不能为空"));
            }
            String parent = d.parent();
            if (parent != null
                    && (parent.equals(d.key())
                            || (spec.dimension(parent).isEmpty()
                                    && model.dimension(parent).isEmpty()))) {
                out.add(Issue.error(target, "上级维度 " + parent + " 不存在"));
            }
            boolean bound =
                    spec.fields().stream()
                            .anyMatch(f -> !f.hidden() && d.key().equals(f.dimension()));
            if (!bound) {
                out.add(Issue.warning(target, "维度 " + d.name() + " 没有被任何未隐藏的字段使用"));
            }
        }
    }

    private static void metrics(
            DatasetSpec spec,
            @Nullable DatasetSpec previous,
            SemanticModel model,
            List<Issue> out) {
        Set<String> keys = new HashSet<>();
        for (MetricSpec m : spec.metrics()) {
            String target = "metric:" + m.key();
            if (!KEY.matcher(m.key()).matches()) {
                out.add(Issue.error(target, "指标标识 " + m.key() + " 只能使用小写字母、数字和下划线"));
            }
            if (!keys.add(m.key())) {
                out.add(Issue.error(target, "指标标识 " + m.key() + " 重复"));
            }
            if (m.name().isBlank() || m.name().length() > MAX_NAME) {
                out.add(Issue.error(target, "指标名称不能为空，最多 64 个字符"));
            }
            Optional<MetricSpec> published =
                    previous == null ? Optional.empty() : previous.metric(m.key());
            if (published.isEmpty() && model.metric(m.key()).isPresent()) {
                out.add(Issue.error(target, "指标标识 " + m.key() + " 已存在。要给已有指标增加口径，请到口径治理中操作"));
            }
            if (published.isEmpty()
                    && model.metric(m.key()).isEmpty()
                    && model.unfiltered().metric(m.key()).isPresent()) {
                out.add(Issue.error(target, "指标标识 " + m.key() + " 已被占用，请换一个标识"));
            }
            if (published.isPresent() && !published.get().computation().equals(m.computation())) {
                out.add(Issue.error(target, "指标 " + m.name() + " 已发布，计算方式不能在这里修改，请到口径治理中新建口径版本"));
            }
            checkComputation(spec, m, target, out);
        }
    }

    /** 指标标识是否已被任一租户使用。只返回是否占用，不透露归属。 */
    public static boolean metricTaken(SemanticModel model, String key) {
        return model.metric(key).isPresent() || model.unfiltered().metric(key).isPresent();
    }

    private static void checkComputation(
            DatasetSpec spec, MetricSpec m, String target, List<Issue> out) {
        boolean single = m.aggregation() != null;
        boolean ratio = m.numerator() != null && m.denominator() != null;
        if (single == ratio) {
            out.add(Issue.error(target, "请选择“聚合”或“比率”，并填完整"));
        }
        for (AggSpec a : java.util.Arrays.asList(m.aggregation(), m.numerator(), m.denominator())) {
            if (a == null) {
                continue;
            }
            Optional<FieldSpec> f = spec.field(a.field());
            if (f.isEmpty()) {
                out.add(Issue.error(target, "指标引用的字段 " + a.field() + " 不存在"));
            } else if (needsMeasure(a.function()) && f.get().role() != SemanticType.MEASURE) {
                out.add(Issue.error(target, "求和、平均、最大、最小只能用于度量字段，" + f.get().name() + " 不是度量"));
            }
        }
        for (FilterSpec flt : m.filters()) {
            if (spec.field(flt.field()).isEmpty()) {
                out.add(Issue.error(target, "过滤条件引用的字段 " + flt.field() + " 不存在"));
            }
            int[] arity = OPS.get(flt.op());
            if (arity == null) {
                out.add(Issue.error(target, "不支持的运算符 " + flt.op()));
            } else if (flt.values().size() < arity[0] || flt.values().size() > arity[1]) {
                out.add(Issue.error(target, "过滤条件 " + flt.field() + " " + flt.op() + " 的取值个数不对"));
            }
        }
    }

    private static boolean needsMeasure(AggFunction fn) {
        return fn == AggFunction.SUM
                || fn == AggFunction.AVG
                || fn == AggFunction.MIN
                || fn == AggFunction.MAX;
    }

    /**
     * What would break if the published version were replaced by {@code spec}, or deleted when {@code
     * spec} is null. Uses by other tenants count too, but are not named.
     */
    public static List<Issue> removals(
            @Nullable DatasetSpec spec, DatasetSpec previous, SemanticModel model) {
        List<Issue> out = new ArrayList<>();
        removedMetrics(spec, previous, model, out);
        removedDimensions(spec, previous, model, out);
        if (spec == null) {
            metricsOnDeletedDataset(previous, model, out);
        } else {
            fieldsCalibersUse(spec, model, out);
        }
        return out;
    }

    private static void removedMetrics(
            @Nullable DatasetSpec spec,
            DatasetSpec previous,
            SemanticModel model,
            List<Issue> out) {
        for (MetricSpec m : previous.metrics()) {
            if (spec != null && spec.metric(m.key()).isPresent()) {
                continue;
            }
            for (var other : model.unfiltered().metrics()) {
                if (other.dependsOn().contains(m.key())) {
                    String who =
                            model.metric(other.key()).isPresent() ? "派生指标 " + other.name() : HIDDEN;
                    out.add(Issue.error("dataset", "不能移除指标 " + m.name() + "：" + who + " 依赖它"));
                }
            }
            boolean own = false;
            for (var q : model.unfiltered().verifiedQueries()) {
                if (q.disabled() || !q.metrics().contains(m.key())) {
                    continue;
                }
                if (q.tenant() == null) {
                    out.add(
                            Issue.error(
                                    "dataset",
                                    "不能移除指标 " + m.name() + "：已验证问题“" + q.question() + "”使用它"));
                } else {
                    own = true;
                }
            }
            if (own) {
                // 问句可能属于其他租户，只说明存在引用，不带出问句内容。
                out.add(
                        Issue.error(
                                "dataset",
                                "不能移除指标 " + m.name() + "：租户新增的已验证问句使用它，请先在口径治理中停用，或联系平台管理员"));
            }
        }
    }

    private static void removedDimensions(
            @Nullable DatasetSpec spec,
            DatasetSpec previous,
            SemanticModel model,
            List<Issue> out) {
        for (DimensionSpec d : previous.dimensions()) {
            if (spec != null && spec.dimension(d.key()).isPresent()) {
                continue;
            }
            for (var ds : model.unfiltered().datasets()) {
                if (!ds.key().equals(previous.key()) && ds.fieldForDimension(d.key()).isPresent()) {
                    String who = model.dataset(ds.key()).isPresent() ? "数据集 " + ds.name() : HIDDEN;
                    out.add(Issue.error("dataset", "不能移除维度 " + d.name() + "：" + who + " 使用它"));
                }
            }
            if (model.rowPolicies().stream().anyMatch(p -> p.dimension().equals(d.key()))) {
                out.add(Issue.error("dataset", "不能移除维度 " + d.name() + "：行级权限规则使用它"));
            }
        }
    }

    /** Metrics of other owners whose default caliber is computed on the dataset being deleted. */
    private static void metricsOnDeletedDataset(
            DatasetSpec previous, SemanticModel model, List<Issue> out) {
        SemanticModel whole = model.unfiltered();
        for (var m : whole.metrics()) {
            boolean own = previous.metric(m.key()).isPresent();
            boolean onThis =
                    whole.caliber(String.valueOf(m.defaultCaliber()))
                            .map(c -> c.dataset().equals(previous.key()))
                            .orElse(false);
            if (!own && onThis) {
                String who = model.metric(m.key()).isPresent() ? "指标 " + m.name() : HIDDEN;
                out.add(Issue.error("dataset", "不能删除：" + who + " 的口径建在这个数据集上"));
            }
        }
    }

    /** Caliber versions on this dataset (also ones made in governance) must keep their fields. */
    private static void fieldsCalibersUse(DatasetSpec spec, SemanticModel model, List<Issue> out) {
        Set<String> published = new HashSet<>();
        SpecCompiler.dataset(spec).fields().forEach(f -> published.add(f.key()));
        for (MetricCaliber c : model.unfiltered().calibers()) {
            if (!c.dataset().equals(spec.key()) || spec.metric(c.metric()).isEmpty()) {
                continue;
            }
            for (AggSpecRef r : refs(c)) {
                if (!published.contains(r.field())) {
                    out.add(
                            Issue.error(
                                    "field:" + r.field(),
                                    "口径 " + c.id() + " 使用字段 " + r.field() + "，不能移除或隐藏"));
                }
            }
        }
    }

    private record AggSpecRef(String field) {}

    private static List<AggSpecRef> refs(MetricCaliber c) {
        List<AggSpecRef> out = new ArrayList<>();
        for (var a : java.util.Arrays.asList(c.aggregation(), c.numerator(), c.denominator())) {
            if (a != null) {
                out.add(new AggSpecRef(a.field()));
            }
        }
        c.filters().forEach(f -> out.add(new AggSpecRef(f.field())));
        if (!c.timeField().isEmpty()) {
            out.add(new AggSpecRef(c.timeField()));
        }
        return out;
    }

    static boolean safeTable(String table, DataSourceType type) {
        if (!FieldInference.SAFE_TABLE.matcher(table).matches()) {
            return false;
        }
        if (FieldInference.reserved(table, type)) {
            return false;
        }
        return type.foundUnquoted(table);
    }

    private static boolean hasColumn(TableMeta t, String column) {
        return t.columns().stream().anyMatch(c -> c.name().equalsIgnoreCase(column));
    }
}
