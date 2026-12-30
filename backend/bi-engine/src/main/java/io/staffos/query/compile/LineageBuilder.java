package io.staffos.query.compile;

import io.staffos.common.Scope;
import io.staffos.common.mask.MaskPattern;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.acl.RowFilter;
import io.staffos.query.compile.SemanticCompiler.BoundDim;
import io.staffos.query.compile.SemanticCompiler.BoundMetric;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.Lineage.FieldInput;
import io.staffos.query.result.Lineage.FieldTrace;
import io.staffos.query.result.Lineage.MetricTrace;
import io.staffos.query.time.ResolvedTime;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.MetricExpression;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.CaliberText;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * Extracts deterministic metric-caliber and field-level lineage directly from the compiler's bound
 * semantic objects so callers can inspect exact source tables, columns, filters and row policies.
 */
final class LineageBuilder {
    private static final Map<String, String> OPS =
            Map.ofEntries(
                    Map.entry("eq", "等于"),
                    Map.entry("ne", "不等于"),
                    Map.entry("in", "属于"),
                    Map.entry("not_in", "不属于"),
                    Map.entry("gt", "大于"),
                    Map.entry("gte", "大于等于"),
                    Map.entry("lt", "小于"),
                    Map.entry("lte", "小于等于"),
                    Map.entry("between", "介于"),
                    Map.entry("like", "包含"),
                    Map.entry("is_null", "为空"));

    private static final Map<String, String> GRAINS =
            Map.of("day", "按日", "week", "按周", "month", "按月", "quarter", "按季", "year", "按年");

    private static final Map<String, String> DAYS =
            Map.of("workday", "工作日", "offday", "休息日", "holiday", "节假日");

    private final Binder binder;
    private final PermissionEngine permissions;

    LineageBuilder(Binder binder, PermissionEngine permissions) {
        this.binder = binder;
        this.permissions = permissions;
    }

    /** Structured lineage bundle produced alongside compiled SQL. */
    record Built(
            List<MetricTrace> metrics,
            List<FieldTrace> fields,
            List<String> rowFilters,
            List<String> maskedFields) {}

    /** Compilation inputs needed to build structured lineage. */
    record Input(
            SemanticModel model,
            Scope scope,
            SemanticQuery query,
            TimeSpec spec,
            ResolvedTime time,
            @Nullable String grain,
            List<BoundMetric> visible,
            List<BoundMetric> computed,
            List<BoundDim> dims,
            Collection<Dataset> datasets,
            Map<String, MaskPattern> masks,
            Map<String, String> baseTables) {

        /** 底表按日期分段时写明本次读取的各段；关联表和其他数据集保持原名。 */
        String table(String dataset, String table, @Nullable String joinInfo) {
            return joinInfo == null ? baseTables.getOrDefault(dataset, table) : table;
        }
    }

    Built build(Input in) {
        List<MetricTrace> metrics = buildMetrics(in);
        Map<String, FieldTrace> fields = new LinkedHashMap<>();
        addMeasureAndCaliberFields(in, fields);
        if (!in.spec().allRecords()) {
            addTimeFields(in, fields);
        }
        addDimensionFields(in, fields);
        addQueryFilterFields(in, fields);
        List<String> rowFilters = new ArrayList<>();
        addRowPolicyFields(in, fields, rowFilters);
        List<String> masked = buildMaskedFields(in);
        return new Built(
                List.copyOf(metrics),
                fields.values().stream().map(f -> dependencies(f, in)).toList(),
                List.copyOf(rowFilters),
                List.copyOf(masked));
    }

    private List<MetricTrace> buildMetrics(Input in) {
        List<MetricTrace> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (BoundMetric m : in.visible()) {
            out.add(metricTrace(m, "PRIMARY", in));
            seen.add(m.metric().key());
        }
        for (BoundMetric m : in.computed()) {
            if (seen.add(m.metric().key())) {
                out.add(metricTrace(m, "COMPONENT", in));
            }
        }
        var pricing = pricing(in);
        if (pricing != null) {
            var price = in.model().metric(Objects.requireNonNull(pricing.value())).orElseThrow();
            var c = in.model().caliber(price.defaultCaliber()).orElseThrow();
            var base = in.computed().getFirst();
            var component =
                    new BoundMetric(
                            price.key(), price.name(), price, c, base.source(), base.dataset());
            out.add(metricTrace(component, "COMPONENT", in));
        }
        for (var derived : in.query().derived()) {
            var ratio = Ratio.parse(derived.expr(), in.visible());
            var calculation = ratio == null ? Calculation.parse(derived.expr()) : null;
            if (calculation != null && calculation.kind().streak()) {
                continue;
            }
            List<String> keys;
            if (ratio != null) {
                keys = List.of(ratio.numerator().column(), ratio.denominator().column());
            } else if (calculation != null) {
                keys =
                        List.of(
                                OutputExpressions.metric(calculation.metric(), in.visible())
                                        .column());
            } else {
                keys =
                        new ExpressionCompiler(
                                        derived.expr(),
                                        OutputExpressions.metricNames(in.visible()),
                                        "")
                                .inputs();
            }
            var col = OutputColumns.derivedColumn(derived, in.visible(), in.spec());
            out.add(
                    new MetricTrace(
                            "derived:" + derived.name(),
                            col.label(),
                            "",
                            0,
                            "QUERY",
                            "DERIVED",
                            "",
                            "",
                            "",
                            col.label(),
                            derived.expr(),
                            "",
                            "",
                            null,
                            keys));
        }
        return out;
    }

    private MetricTrace metricTrace(BoundMetric m, String role, Input in) {
        MetricCaliber c = m.caliber();
        String summary = CaliberText.describe(c, in.model());
        String expr = c.expression();
        if (expr != null) {
            return new MetricTrace(
                    m.metric().key(),
                    m.label(),
                    c.id(),
                    c.version(),
                    m.source().name(),
                    role,
                    "",
                    "",
                    "",
                    summary,
                    expr,
                    "",
                    c.additivity().name(),
                    c.approver(),
                    MetricExpression.metrics(expr));
        }
        Dataset ds = m.dataset();
        String tfKey = in.spec().field() == null ? c.timeField() : in.spec().field();
        return new MetricTrace(
                m.metric().key(),
                m.label(),
                c.id(),
                c.version(),
                m.source().name(),
                role,
                ds.key(),
                ds.name(),
                in.table(ds.key(), ds.baseLabel(), null),
                summary,
                formula(c, ds),
                in.spec().allRecords() ? "" : fieldLabel(tfKey, ds, in.model()),
                c.additivity().name(),
                c.approver(),
                List.of());
    }

    private void addMeasureAndCaliberFields(Input in, Map<String, FieldTrace> fields) {
        for (BoundMetric m : in.computed()) {
            Dataset ds = m.dataset();
            MetricCaliber c = m.caliber();
            if (c.isRatio()) {
                addAggField(
                        fields,
                        m,
                        Objects.requireNonNull(c.numerator()),
                        m.label() + " · 分子",
                        in,
                        "分子");
                addAggField(
                        fields,
                        m,
                        Objects.requireNonNull(c.denominator()),
                        m.label() + " · 分母",
                        in,
                        "分母");
            } else {
                Aggregation single = c.aggregation();
                if (single != null) {
                    addAggField(fields, m, single, m.label() + " (" + c.id() + ")", in, "");
                }
            }
            for (FieldFilter ff : c.filters()) {
                ds.field(ff.field())
                        .ifPresent(df ->
                                putField(
                                        fields,
                                        fieldTrace(
                                                "CALIBER_FILTER",
                                                ds,
                                                df,
                                                in.model(),
                                                formatFilter(ff.op(), ff.values())
                                                        + "（"
                                                        + m.label()
                                                        + " 口径内置）",
                                                false,
                                                List.of(m.column()),
                                                null)));
            }
            for (FieldFilter ff : ds.baseFilters()) {
                ds.field(ff.field())
                        .ifPresent(df ->
                                putField(
                                        fields,
                                        fieldTrace(
                                                "DATASET_FILTER",
                                                ds,
                                                df,
                                                in.model(),
                                                formatFilter(ff.op(), ff.values()) + "（数据集默认过滤）",
                                                false,
                                                List.of(m.column()),
                                                null)));
            }
            for (Dataset.Join j : ds.joins()) {
                for (FieldFilter ff : j.filters()) {
                    ds.field(ff.field())
                            .ifPresent(df ->
                                    putField(
                                            fields,
                                            fieldTrace(
                                                    "DATASET_FILTER",
                                                    ds,
                                                    df,
                                                    in.model(),
                                                    formatFilter(ff.op(), ff.values()) + "（维表默认过滤）",
                                                    false,
                                                    List.of(m.column()),
                                                    null)));
                }
            }
        }
    }

    private static io.staffos.query.protocol.SemanticQuery.@Nullable Projection pricing(Input in) {
        if (in.query().metrics().size() != 1) {
            return null;
        }
        var p = in.query().metrics().getFirst().projection();
        return p != null && p.pricing() ? p : null;
    }

    private void addAggField(
            Map<String, FieldTrace> fields,
            BoundMetric m,
            Aggregation a,
            String tag,
            Input in,
            String part) {
        Dataset ds = m.dataset();
        if (pricing(in) != null) {
            var expression = ds.field(a.field()).orElseThrow();
            for (String key : expression.inputs()) {
                var raw = ds.field(key).orElseThrow();
                putField(
                        fields,
                        fieldTrace(
                                "METRIC",
                                ds,
                                raw,
                                in.model(),
                                aggSql(a, expression) + " · " + tag,
                                false,
                                List.of(m.column()),
                                part.equals("分母") ? "同一有效行集合的数量和" : "逐行相乘后求和"));
            }
            return;
        }
        String operation =
                switch (a.fn()) {
                    case SUM -> "求和";
                    case COUNT -> "计数";
                    case COUNT_DISTINCT -> "去重计数";
                    case AVG -> "平均值";
                    case MAX -> "最大值";
                    case MIN -> "最小值";
                };
        ds.field(a.field())
                .ifPresent(df -> {
                    String fn = aggSql(a, df);
                    putField(
                            fields,
                            fieldTrace(
                                    "METRIC",
                                    ds,
                                    df,
                                    in.model(),
                                    fn + " · " + tag,
                                    false,
                                    List.of(m.column()),
                                    part + operation));
                });
    }

    private void addTimeFields(Input in, Map<String, FieldTrace> fields) {
        StringBuilder rule = new StringBuilder();
        if (in.spec().range() == null) {
            rule.append("截至 ").append(in.time().end()).append(" 的最新可用快照");
        } else {
            rule.append(in.time().start()).append(" ~ ").append(in.time().end());
        }
        if (in.grain() != null) {
            rule.append(" · ").append(GRAINS.getOrDefault(in.grain(), in.grain()));
        }
        ResolvedTime.Days only = in.time().only();
        if (only != null) {
            rule.append(" · 只含").append(DAYS.get(only.kind()));
        }
        if (!in.time().compare().isEmpty()) {
            rule.append(" · 含对比期");
        }
        String text = rule.toString();
        for (BoundMetric m : in.computed()) {
            Dataset ds = m.dataset();
            String tfKey = in.spec().field() == null ? m.caliber().timeField() : in.spec().field();
            ds.field(tfKey)
                    .ifPresent(df ->
                            putField(fields, fieldTrace("TIME", ds, df, in.model(), text, false)));
        }
    }

    private void addDimensionFields(Input in, Map<String, FieldTrace> fields) {
        for (Dataset ds : in.datasets()) {
            for (BoundDim d : in.dims()) {
                ds.fieldForDimension(d.dim().key())
                        .ifPresent(df -> {
                            boolean isMasked = in.masks().containsKey(d.column());
                            String rule = isMasked ? "分组维度 · 输出已脱敏" : "分组维度";
                            putField(
                                    fields,
                                    fieldTrace("DIMENSION", ds, df, in.model(), rule, isMasked));
                        });
            }
        }
    }

    private void addQueryFilterFields(Input in, Map<String, FieldTrace> fields) {
        FilterNode root = in.query().filters();
        if (root == null) {
            return;
        }
        for (Dataset ds : in.datasets()) {
            for (FilterNode leaf : root.leaves()) {
                String name = leaf.field();
                if (name == null) {
                    continue;
                }
                DatasetField df = resolveFilterField(name, ds, in.model(), in.scope());
                if (df == null) {
                    continue;
                }
                if (leaf.comparesFields() && leaf.value() instanceof String right) {
                    var other = ds.field(right).orElseThrow();
                    String relation =
                            switch (java.util.Objects.requireNonNull(leaf.op())) {
                                case "lt_field" -> "小于";
                                case "eq_field" -> "等于";
                                case "ne_field" -> "不等于";
                                case "gt_field" -> "大于";
                                case "lte_field" -> "不高于";
                                default -> "不低于";
                            };
                    String comparison =
                            "逐行比较："
                                    + fieldLabel(name, ds, in.model())
                                    + relation
                                    + fieldLabel(right, ds, in.model());
                    putField(
                            fields,
                            fieldTrace("QUERY_FILTER", ds, df, in.model(), comparison, false));
                    putField(
                            fields,
                            fieldTrace("QUERY_FILTER", ds, other, in.model(), comparison, false));
                    continue;
                }
                String rule = formatLeafValue(leaf.op(), leaf.value()) + "（本次提问过滤）";
                putField(fields, fieldTrace("QUERY_FILTER", ds, df, in.model(), rule, false));
            }
        }
    }

    private void addRowPolicyFields(
            Input in, Map<String, FieldTrace> fields, List<String> rowFilters) {
        Set<String> seenSummaries = new LinkedHashSet<>();
        for (Dataset ds : in.datasets()) {
            for (RowFilter rf : permissions.rowFilters(in.model(), ds, in.scope())) {
                if (rf instanceof RowFilter.In ri) {
                    String label = fieldLabel(ri.field().key(), ds, in.model());
                    String vals = String.join("、", ri.values());
                    String summary = label + member(ri) + "{" + vals + "}";
                    if (seenSummaries.add(summary)) {
                        rowFilters.add(summary);
                    }
                    putField(
                            fields,
                            fieldTrace(
                                    "ROW_POLICY",
                                    ds,
                                    ri.field(),
                                    in.model(),
                                    policyRule(ri),
                                    false));
                } else if (rf instanceof RowFilter.AnyOf any) {
                    addAnyOfPolicy(ds, any, in.model(), fields, rowFilters, seenSummaries);
                }
            }
        }
    }

    private static String member(RowFilter.In in) {
        return in.exclude() ? " ∉ " : " ∈ ";
    }

    private static String policyRule(RowFilter.In in) {
        return (in.exclude() ? "不属于 " : "属于 ") + String.join("、", in.values()) + "（行级权限注入）";
    }

    private void addAnyOfPolicy(
            Dataset ds,
            RowFilter.AnyOf any,
            SemanticModel model,
            Map<String, FieldTrace> fields,
            List<String> rowFilters,
            Set<String> seenSummaries) {
        if (any.branches().isEmpty()) {
            String summary = ds.name() + "：无可见数据行（权限限制）";
            if (seenSummaries.add(summary)) {
                rowFilters.add(summary);
            }
            return;
        }
        List<String> branchTexts = new ArrayList<>();
        for (List<RowFilter.In> branch : any.branches()) {
            List<String> parts = new ArrayList<>();
            for (RowFilter.In ri : branch) {
                String label = fieldLabel(ri.field().key(), ds, model);
                String vals = String.join("、", ri.values());
                parts.add(label + member(ri) + "{" + vals + "}");
                putField(
                        fields,
                        fieldTrace("ROW_POLICY", ds, ri.field(), model, policyRule(ri), false));
            }
            branchTexts.add(String.join(" 且 ", parts));
        }
        String summary = String.join(" 或 ", branchTexts);
        if (seenSummaries.add(summary)) {
            rowFilters.add(summary);
        }
    }

    private List<String> buildMaskedFields(Input in) {
        if (in.masks().isEmpty()) {
            return List.of();
        }
        Map<String, String> dimNames = new LinkedHashMap<>();
        in.dims().forEach(d -> dimNames.put(d.column(), d.label()));
        List<String> out = new ArrayList<>();
        for (String col : in.masks().keySet()) {
            out.add(dimNames.getOrDefault(col, col));
        }
        return out;
    }

    private @Nullable DatasetField resolveFilterField(
            String name, Dataset ds, SemanticModel model, Scope scope) {
        DatasetField f = ds.field(name).orElse(null);
        if (f != null && f.dimension() == null) {
            return f;
        }
        Dimension dim =
                f == null
                        ? binder.dimensionOrNull(model, name, scope)
                        : model.dimension(f.dimension()).orElse(null);
        if (dim != null) {
            return ds.fieldForDimension(dim.key()).orElse(f);
        }
        return f;
    }

    private static FieldTrace fieldTrace(
            String role,
            Dataset ds,
            DatasetField df,
            SemanticModel model,
            String rule,
            boolean masked) {
        return fieldTrace(role, ds, df, model, rule, masked, List.of(), null);
    }

    private static FieldTrace fieldTrace(
            String role,
            Dataset ds,
            DatasetField df,
            SemanticModel model,
            String rule,
            boolean masked,
            List<String> keys,
            @Nullable String operation) {
        String table = ds.baseLabel();
        String joinInfo = null;
        String alias = df.alias();
        if (!alias.isEmpty() && !alias.equals(ds.baseAlias())) {
            for (Dataset.Join j : ds.joins()) {
                if (j.alias().equals(alias)) {
                    table = j.table();
                    joinInfo =
                            (j.type() == JoinType.LEFT ? "LEFT JOIN " : "JOIN ")
                                    + j.table()
                                    + " ON "
                                    + (j.binding() == null
                                            ? j.on()
                                            : BaseTables.condition(
                                                            ds,
                                                            j,
                                                            Dialect.of(
                                                                    model.dataSource(
                                                                                    ds.dataSource())
                                                                            .orElseThrow()
                                                                            .dialect()))
                                                    .text());
                    break;
                }
            }
        }
        String column = df.calculated() ? df.expr() : stripAlias(df.expr());
        String name = fieldLabel(df.key(), ds, model);
        return new FieldTrace(
                role,
                ds.key(),
                ds.name(),
                df.key(),
                name,
                table,
                column,
                df.calculated() || !df.inputs().isEmpty(),
                joinInfo,
                rule,
                masked,
                keys,
                operation,
                List.of());
    }

    // 数据集级条件只关联本数据集的原子指标，时间条件还要匹配实际时间字段。
    private static FieldTrace dependencies(FieldTrace f, Input in) {
        Dataset ds = in.model().dataset(f.dataset()).orElseThrow();
        List<String> targets = f.metricKeys();
        if (targets.isEmpty()) {
            targets =
                    in.computed().stream()
                            .filter(m -> m.dataset().key().equals(f.dataset()))
                            .filter(m ->
                                    !"TIME".equals(f.role())
                                            || f.fieldKey()
                                                    .equals(
                                                            in.spec().field() == null
                                                                    ? m.caliber().timeField()
                                                                    : in.spec().field()))
                            .map(BoundMetric::column)
                            .toList();
        }
        List<FieldInput> inputs = new ArrayList<>();
        if (!f.masked() && !ds.field(f.fieldKey()).orElseThrow().inputs().isEmpty()) {
            collectInputs(ds, f.fieldKey(), in, new LinkedHashSet<>(), inputs);
        }
        return new FieldTrace(
                f.role(),
                f.dataset(),
                f.datasetName(),
                f.fieldKey(),
                f.fieldName(),
                in.table(f.dataset(), f.table(), f.joinInfo()),
                f.column(),
                f.calculated(),
                f.joinInfo(),
                f.rule(),
                f.masked(),
                targets,
                f.operation(),
                inputs);
    }

    private static void collectInputs(
            Dataset ds, String key, Input in, Set<String> visited, List<FieldInput> inputs) {
        if (!visited.add(key)) {
            return;
        }
        for (String source : ds.field(key).orElseThrow().inputs()) {
            var df = ds.field(source).orElse(null);
            if (df == null || df.sensitivity() > in.scope().clearance()) {
                continue;
            }
            var trace = fieldTrace("INPUT", ds, df, in.model(), "", false);
            inputs.add(
                    new FieldInput(
                            key,
                            source,
                            trace.fieldName(),
                            in.table(ds.key(), trace.table(), trace.joinInfo()),
                            trace.column(),
                            trace.joinInfo(),
                            trace.calculated()));
            collectInputs(ds, source, in, visited, inputs);
        }
    }

    private static void putField(Map<String, FieldTrace> map, FieldTrace trace) {
        String key =
                trace.role()
                        + "|"
                        + trace.dataset()
                        + "|"
                        + trace.fieldKey()
                        + "|"
                        + trace.table()
                        + "|"
                        + trace.column()
                        + "|"
                        + trace.rule()
                        + trace.metricKeys()
                        + trace.operation();
        map.putIfAbsent(key, trace);
    }

    private static String fieldLabel(String key, Dataset ds, SemanticModel model) {
        DatasetField df = ds.field(key).orElse(null);
        if (df != null && df.dimension() != null) {
            String dimName = model.dimension(df.dimension()).map(Dimension::name).orElse(null);
            if (dimName != null && !dimName.isBlank()) {
                return dimName;
            }
        }
        return CaliberText.field(key, ds);
    }

    private static String formula(MetricCaliber c, Dataset ds) {
        if (c.isRatio()) {
            Aggregation num = Objects.requireNonNull(c.numerator());
            Aggregation den = Objects.requireNonNull(c.denominator());
            return aggSql(num, ds.field(num.field()).orElse(null))
                    + " / "
                    + aggSql(den, ds.field(den.field()).orElse(null));
        }
        Aggregation a = c.aggregation();
        return a == null ? "" : aggSql(a, ds.field(a.field()).orElse(null));
    }

    private static String aggSql(Aggregation a, @Nullable DatasetField df) {
        String col = df == null ? a.field() : (df.calculated() ? df.expr() : stripAlias(df.expr()));
        return a.fn() == AggFunction.COUNT_DISTINCT
                ? "COUNT(DISTINCT " + col + ")"
                : a.fn().name() + "(" + col + ")";
    }

    private static String stripAlias(String expr) {
        int dot = expr.indexOf('.');
        return dot < 0 ? expr : expr.substring(dot + 1);
    }

    private static String formatFilter(@Nullable String op, List<Object> values) {
        String opText = op == null ? "" : OPS.getOrDefault(op, op);
        String valText = values.stream().map(String::valueOf).collect(Collectors.joining("、"));
        return valText.isEmpty() ? opText : opText + " " + valText;
    }

    private static String formatLeafValue(@Nullable String op, @Nullable Object value) {
        String opText = op == null ? "" : OPS.getOrDefault(op, op);
        if (value == null) {
            return opText;
        }
        if (value instanceof List<?> list) {
            String joined = list.stream().map(String::valueOf).collect(Collectors.joining("、"));
            return opText + " " + joined;
        }
        return opText + " " + value;
    }
}
