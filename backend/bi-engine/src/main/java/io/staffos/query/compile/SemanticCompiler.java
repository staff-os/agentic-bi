package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.common.mask.MaskPattern;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.acl.RowFilter;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.time.ResolvedTime;
import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.NonAdditiveSpec;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.CaliberResolver;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Compiles {@code semq/v1} queries to SQL.
 *
 * <p>Pipeline: bind names; resolve calibers (explicit, personal, default); check permissions;
 * resolve time; group metrics into branches by dataset, time field and additivity; aggregate each
 * branch on its own with conditional aggregates (so each caliber keeps its own filters); combine
 * branches by drill-across (UNION ALL, then one row per dimension tuple) so no join can repeat
 * rows; apply derived expressions, comparisons, having, order and limit; optionally add a total row
 * recomputed from raw rows, which keeps ratios and distinct counts correct.
 */
public final class SemanticCompiler {
    static final String TOTAL_FLAG = "bi_is_total";

    private final Binder binder = new Binder();
    private final MetricBinding metricBinding = new MetricBinding(binder, new CaliberResolver());
    private final PermissionEngine permissions;
    private final TimeResolver timeResolver;
    private final LineageBuilder lineageBuilder;
    private final QueryPeriods periods;
    private final JsonMapper canonical =
            JsonMapper.builder()
                    .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
                    .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .build();

    /**
     * Row limits.
     *
     * @param defaultLimit used when the query has none
     * @param maxLimit larger limits are rejected with RESULT_TOO_LARGE
     */
    public record Limits(int defaultLimit, int maxLimit, boolean exact) {
        public Limits(int defaultLimit, int maxLimit) {
            this(defaultLimit, maxLimit, false);
        }
    }

    public SemanticCompiler(PermissionEngine permissions, TimeResolver timeResolver) {
        this(permissions, timeResolver, new QueryPeriods(Map.of()));
    }

    public SemanticCompiler(
            PermissionEngine permissions, TimeResolver timeResolver, QueryPeriods periods) {
        this.periods = periods;
        this.permissions = permissions;
        this.timeResolver = timeResolver;
        this.lineageBuilder = new LineageBuilder(binder, permissions);
    }

    public boolean coversScope(
            SemanticModel model, String metric, Scope scope, Map<String, List<String>> values) {
        return permissions.allowsEvent(model.forTenant(scope.tenant()), metric, scope, values);
    }

    /** What time phrases are read by. */
    public TimeResolver time() {
        return timeResolver;
    }

    /** The day relative periods are counted from. */
    public java.time.LocalDate today() {
        return timeResolver.today();
    }

    /** The dates a range covers today. */
    public Period period(TimeSpec.@Nullable TimeRange range) {
        ResolvedTime t =
                timeResolver.resolve(new TimeSpec(null, null, range, List.of(), null, null));
        return new Period(t.start(), t.end());
    }

    record BoundMetric(
            String column,
            String label,
            Metric metric,
            MetricCaliber caliber,
            CaliberResolver.Source source,
            Dataset dataset) {}

    record BoundDim(String column, String label, Dimension dim) {}

    /** One aggregation unit: metrics computed together on one dataset over one period. */
    record Branch(
            Dataset dataset,
            String timeField,
            boolean lastValue,
            @Nullable NonAdditiveSpec nonAdditive,
            Period period,
            String suffix,
            List<BoundMetric> metrics) {}

    /**
     * Compiles a query for a user. Whatever model is passed in, only shared objects and those of the
     * user's tenant exist here; no role, administrators included, reaches another tenant's.
     */
    public CompiledQuery compile(
            SemanticQuery q, SemanticModel source, Scope scope, Limits limits) {
        SemanticModel model = source.forTenant(scope.tenant());
        List<String> warnings = new ArrayList<>();
        MetricBinding.Bound bound = metricBinding.bind(q, model, scope, warnings, permissions);
        List<BoundMetric> metrics = bound.visible();
        List<BoundMetric> computed = bound.computed();
        List<BoundDim> dims = bindDims(q, model, scope);
        Map<String, Dataset> datasets = datasets(q, computed);
        String dataSource = dataSource(datasets);
        Map<String, MaskPattern> masks =
                checkCoverage(model, scope, datasets.values(), metrics, computed, dims);
        TimeSpec spec = periods.choose(scope.tenant(), timeResolver, q, bound, datasets, warnings);
        boolean latest = spec.range() == null;
        // 最新日只用业务时钟确定上界，实际快照日由授权 SQL 一并返回。
        ResolvedTime time =
                timeResolver.resolve(
                        latest
                                ? new TimeSpec(
                                        null,
                                        null,
                                        TimeSpec.TimeRange.relative("today", null),
                                        List.of(),
                                        spec.timezone(),
                                        spec.calendar())
                                : spec,
                        scope.tenant());
        q = QueryPeriods.effective(q, spec);
        var lineageTime = spec.allRecords() || latest ? null : time;
        String grain = spec.compare().isEmpty() ? spec.grain() : null;
        if (spec.grain() != null && !spec.compare().isEmpty()) {
            warnings.add("对比查询按整段区间汇总，不按 " + spec.grain() + " 拆分");
        }
        Integer askedLimit = q.limit();
        int limit = askedLimit == null ? limits.defaultLimit() : askedLimit;
        if (limit > limits.maxLimit()) {
            throw new BiException(
                    ErrorCode.RESULT_TOO_LARGE,
                    "limit " + limit + " exceeds the quota of " + limits.maxLimit() + " rows",
                    Map.of("limit", limit, "max", limits.maxLimit()));
        }
        Dialect dialect = Dialect.of(model.dataSource(dataSource).orElseThrow().dialect());
        Ctx ctx =
                new Ctx(
                        model,
                        scope,
                        dialect,
                        spec,
                        time,
                        grain,
                        q,
                        masks.keySet(),
                        limits.exact());
        List<Branch> branches = branches(computed, spec, time);
        Map<String, String> baseTables = BaseTables.read(branches, warnings, latest);
        List<String> cols = metricColumns(computed, spec);
        List<OutputColumn> out = OutputColumns.outputColumns(metrics, dims, grain, q, spec);
        if (latest) {
            SnapshotDay.validate(out, computed, permissions, scope);
        }
        boolean total =
                "total".equals(q.effectiveOptions().rollup()) && (!dims.isEmpty() || grain != null);
        if (q.detailRows()) {
            DetailQueries.validate(q, branches, metrics, masks);
        }
        var conv = ConversionCompiler.tryCompile(ctx, metrics, dims, permissions);
        Sql sql =
                ConversionCompiler.CompiledConversion.sqlOr(
                        conv,
                        () -> assemble(ctx, branches, cols, metrics, dims, limit, total, out));
        for (BoundMetric m : metrics) {
            if (total && m.caliber().additivity() == Additivity.NON_ADDITIVE) {
                warnings.add(m.metric().key() + " 为不可加指标，合计行已按口径重新计算");
            }
            if (!latest && m.caliber().additivity() == Additivity.SEMI_ADDITIVE) {
                warnings.add(m.metric().key() + " 为半可加指标，沿时间取期末值");
            }
        }
        OutputExpressions.warn(q, warnings);
        OutputExpressions.warnDays(spec, time, warnings);
        List<BoundMetric> all = new ArrayList<>(metrics);
        all.addAll(computed);
        List<String> caliberIds = all.stream().map(m -> m.caliber().id()).distinct().toList();
        BaseTables.caliberNotices(model, all, lineageTime, warnings);
        String acl = permissions.fingerprint(model, scope);
        String fingerprint = fingerprint(q, all, dims, time);
        if (latest) {
            fingerprint = Hashing.shortSha256("latest|" + fingerprint);
        }
        LineageBuilder.Built trace =
                lineageBuilder.build(
                        new LineageBuilder.Input(
                                model,
                                scope,
                                q,
                                spec,
                                time,
                                grain,
                                metrics,
                                computed,
                                dims,
                                datasets.values(),
                                masks,
                                baseTables));
        var applied = QueryBindings.of(datasets, branches, model, time, fingerprint);
        return new CompiledQuery(
                q,
                dataSource,
                dialect,
                sql.text(),
                sql.params(),
                out,
                caliberIds,
                ConversionCompiler.CompiledConversion.datasetsOr(conv, applied.datasets()),
                lineageTime,
                limit,
                total,
                warnings,
                applied.fingerprint(),
                Hashing.shortSha256(sql.text() + "|" + sql.params()),
                acl,
                model.version(),
                masks,
                QueryBindings.labels(dims, masks.keySet()),
                trace.metrics(),
                trace.fields(),
                trace.rowFilters(),
                trace.maskedFields(),
                applied.targets(),
                latest ? time : null);
    }

    // ---------------------------------------------------------------- values

    /**
     * 读取维度实际取值的查询，用来识别问题里的客户、地区、产品等名称。权限与取数相同：无权查看或只能看脱敏值的字段返回空，行权限写入筛选。
     *
     * @param only 只核对这些值是否存在；为空时读取全部取值
     */
    public java.util.Optional<ValueQuery> values(
            SemanticModel model,
            Dataset ds,
            String dimension,
            Scope scope,
            List<String> only,
            int limit) {
        DatasetField f = ds.fieldForDimension(dimension).orElse(null);
        if (f == null || f.semanticType() == SemanticType.TIME) {
            return java.util.Optional.empty();
        }
        try {
            permissions.requireDomain(model, ds.domain(), scope, "dataset " + ds.key());
            if (permissions.access(ds, f, scope) != null) {
                return java.util.Optional.empty();
            }
        } catch (BiException e) {
            return java.util.Optional.empty();
        }
        Dialect dialect = Dialect.of(model.dataSource(ds.dataSource()).orElseThrow().dialect());
        Set<String> aliases = new LinkedHashSet<>(f.uses());
        Sql where = new Sql().add(" WHERE " + f.expr() + " IS NOT NULL");
        if (!only.isEmpty()) {
            where.add(" AND ").add(Predicates.probe(f, only, dialect));
        }
        List<RowFilter> rows = permissions.rowFilters(model, ds, scope);
        for (RowFilter rf : rows) {
            where.add(" AND ").add(RowFilterSql.of(rf, aliases, dialect));
        }
        // 没有行权限时直接读维表，不必扫描事实表。
        if (ds.joins().stream().anyMatch(j -> j.binding() != null && aliases.contains(j.alias()))) {
            // 受时间约束的维表不能绕开本轮事实日期范围返回可选值。
            return java.util.Optional.empty();
        }
        String own = aliases.size() == 1 ? aliases.iterator().next() : "";
        Sql from =
                ds.joins().stream()
                        .filter(j -> j.binding() == null && rows.isEmpty() && j.alias().equals(own))
                        .map(j -> new Sql().add(j.table() + " " + j.alias()))
                        .findFirst()
                        .orElseGet(() ->
                                BaseTables.from(
                                        ds, aliases, null, f.expr() + where.text(), dialect));
        Sql sql =
                new Sql()
                        .add("SELECT DISTINCT " + f.expr() + " AS v FROM ")
                        .add(from)
                        .add(where)
                        .add(dialect.page("", limit));
        return java.util.Optional.of(new ValueQuery(ds.dataSource(), sql.text(), sql.params()));
    }

    // ---------------------------------------------------------------- binding

    private List<BoundDim> bindDims(SemanticQuery q, SemanticModel model, Scope scope) {
        Map<String, BoundDim> out = new LinkedHashMap<>();
        for (DimensionRef ref : q.dimensions()) {
            Dimension d = binder.dimension(model, ref.dimension(), scope);
            if (ref.level() != null) {
                Dimension level = binder.dimension(model, ref.level(), scope);
                if (!d.key().equals(level.parent())) {
                    throw new BiException(
                            ErrorCode.INVALID_QUERY,
                            level.key() + " is not a level under " + d.key());
                }
                d = level;
            }
            String label = ref.alias() == null ? d.name() : ref.alias();
            out.putIfAbsent(d.key(), new BoundDim(d.key(), label, d));
        }
        return List.copyOf(out.values());
    }

    private static Map<String, Dataset> datasets(SemanticQuery q, List<BoundMetric> metrics) {
        Map<String, Dataset> out = new LinkedHashMap<>();
        for (BoundMetric m : metrics) {
            String pinned = q.dataset();
            if (pinned != null && !pinned.equals(m.dataset().key())) {
                throw new BiException(
                        ErrorCode.INCOMPATIBLE_GRAIN,
                        m.metric().key() + " is not computed on dataset " + q.dataset(),
                        Map.of("metric", m.metric().key(), "dataset", m.dataset().key()));
            }
            out.put(m.dataset().key(), m.dataset());
        }
        return out;
    }

    private static String dataSource(Map<String, Dataset> datasets) {
        Set<String> sources = new LinkedHashSet<>();
        datasets.values().forEach(d -> sources.add(d.dataSource()));
        if (sources.size() > 1) {
            throw new BiException(
                    ErrorCode.INCOMPATIBLE_GRAIN,
                    "Metrics come from different data sources "
                            + sources
                            + "; query them separately",
                    Map.of("dataSources", List.copyOf(sources)));
        }
        return sources.iterator().next();
    }

    /** Checks access to every object the query reads; returns the masked dimension columns. */
    private Map<String, MaskPattern> checkCoverage(
            SemanticModel model,
            Scope scope,
            java.util.Collection<Dataset> datasets,
            List<BoundMetric> metrics,
            List<BoundMetric> computed,
            List<BoundDim> dims) {
        for (BoundMetric m : metrics) {
            permissions.requireDomain(
                    model, m.metric().domain(), scope, "metric " + m.metric().key());
        }
        for (BoundMetric m : computed) {
            permissions.requireDomain(
                    model, m.metric().domain(), scope, "metric " + m.metric().key());
            for (Aggregation a : aggregations(m.caliber())) {
                permissions.requireField(
                        m.dataset(), m.dataset().field(a.field()).orElseThrow(), scope);
            }
            NonAdditiveSql.requireAccess(
                    m.dataset(), m.caliber().nonAdditive(), permissions, scope);
        }
        Map<String, MaskPattern> masks = new LinkedHashMap<>();
        for (Dataset ds : datasets) {
            permissions.requireDomain(model, ds.domain(), scope, "dataset " + ds.key());
            for (BoundDim d : dims) {
                permissions.requireDomain(
                        model, d.dim().domain(), scope, "dimension " + d.dim().key());
                DatasetField f =
                        ds.fieldForDimension(d.dim().key())
                                .orElseThrow(() -> incompatible(ds, d.dim().key(), model));
                MaskPattern mask = permissions.access(ds, f, scope);
                if (mask != null) {
                    // 各数据集的取值合并在同一列，只能按最严的方式显示。
                    masks.merge(d.column(), mask, MaskPattern::strictest);
                }
            }
        }
        return masks;
    }

    private static BiException incompatible(Dataset ds, String dimension, SemanticModel model) {
        List<String> available =
                ds.fields().stream()
                        .map(DatasetField::dimension)
                        .filter(java.util.Objects::nonNull)
                        .filter(k -> model.dimension(k).isPresent())
                        .toList();
        return new BiException(
                ErrorCode.INCOMPATIBLE_GRAIN,
                "Dimension " + dimension + " is not available on dataset " + ds.key(),
                Map.of(
                        "dimension",
                        dimension,
                        "dataset",
                        ds.key(),
                        "availableDimensions",
                        available));
    }

    private static List<Aggregation> aggregations(MetricCaliber c) {
        List<Aggregation> out = new ArrayList<>();
        for (Aggregation a :
                java.util.Arrays.asList(c.aggregation(), c.numerator(), c.denominator())) {
            if (a != null) {
                out.add(a);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- planning

    private static List<Branch> branches(List<BoundMetric> metrics, TimeSpec spec, ResolvedTime t) {
        Map<String, Period> periods = new LinkedHashMap<>();
        periods.put("", t.period());
        t.compare().forEach((name, p) -> periods.put("__prev_" + name, p));
        List<Branch> out = new ArrayList<>();
        for (var period : periods.entrySet()) {
            Map<String, List<BoundMetric>> groups = new LinkedHashMap<>();
            for (BoundMetric m : metrics) {
                String timeField = spec.field() == null ? m.caliber().timeField() : spec.field();
                boolean last =
                        m.caliber().nonAdditive() == null
                                && m.caliber().additivity() == Additivity.SEMI_ADDITIVE;
                groups.computeIfAbsent(
                                NonAdditiveSql.groupKey(m, timeField, last), k -> new ArrayList<>())
                        .add(m);
            }
            for (List<BoundMetric> g : groups.values()) {
                BoundMetric first = g.get(0);
                String timeField =
                        spec.field() == null ? first.caliber().timeField() : spec.field();
                var na = first.caliber().nonAdditive();
                boolean last =
                        na == null && first.caliber().additivity() == Additivity.SEMI_ADDITIVE;
                out.add(
                        new Branch(
                                first.dataset(),
                                timeField,
                                last,
                                na,
                                period.getValue(),
                                period.getKey(),
                                g));
            }
        }
        return out;
    }

    private static List<String> metricColumns(List<BoundMetric> metrics, TimeSpec spec) {
        List<String> cols = new ArrayList<>();
        for (BoundMetric m : metrics) {
            cols.add(m.column());
        }
        for (String c : spec.compare()) {
            for (BoundMetric m : metrics) {
                cols.add(m.column() + "__prev_" + c);
            }
        }
        return cols;
    }

    // ---------------------------------------------------------------- SQL

    /** Per-compilation context. */
    record Ctx(
            SemanticModel model,
            Scope scope,
            Dialect dialect,
            TimeSpec spec,
            ResolvedTime time,
            @Nullable String grain,
            SemanticQuery query,
            Set<String> masked,
            boolean exact) {}

    private Sql assemble(
            Ctx ctx,
            List<Branch> branches,
            List<String> cols,
            List<BoundMetric> metrics,
            List<BoundDim> dims,
            int limit,
            boolean total,
            List<OutputColumn> out) {
        Sql sql = new Sql().add("WITH ");
        if (ctx.query().detailRows()) {
            sql.add("m AS (")
                    .add(branch(ctx, branches.getFirst(), cols, dims, ctx.grain()))
                    .add(")");
        } else {
            sql.add(ctes(ctx, "b", "m", branches, cols, dims, ctx.grain()));
        }
        if (total) {
            sql.add(", ").add(ctes(ctx, "bt", "mt", branches, cols, List.of(), null));
        }
        Sql detail = finalSelect(ctx, "m", metrics, dims, ctx.grain(), out, true, limit);
        if (!total) {
            return sql.add(" ").add(detail);
        }
        Sql totals = finalSelect(ctx, "mt", metrics, dims, ctx.grain(), out, false, limit);
        sql.add(" SELECT * FROM (SELECT d.*, 0 AS " + TOTAL_FLAG + " FROM (")
                .add(detail)
                .add(") d UNION ALL SELECT t.*, 1 AS " + TOTAL_FLAG + " FROM (")
                .add(totals)
                .add(") t) u ORDER BY " + TOTAL_FLAG);
        String order = ResultClauses.orderBy(ctx, out, dims, Map.of(), Map.of());
        if (!order.isEmpty()) {
            sql.add(", " + order);
        }
        return sql;
    }

    private Sql ctes(
            Ctx ctx,
            String b,
            String m,
            List<Branch> branches,
            List<String> cols,
            List<BoundDim> dims,
            @Nullable String grain) {
        Sql sql = new Sql().add(b + " AS (");
        for (int i = 0; i < branches.size(); i++) {
            if (i > 0) {
                sql.add(" UNION ALL ");
            }
            sql.add(branch(ctx, branches.get(i), cols, dims, grain));
        }
        sql.add("), " + m + " AS (SELECT ");
        List<String> keys = new ArrayList<>();
        dims.forEach(d -> keys.add(d.column()));
        if (grain != null) {
            keys.add("period");
        }
        List<String> select = new ArrayList<>(keys);
        for (String c : cols) {
            select.add("MAX(" + c + ") AS " + c);
        }
        if (ctx.spec().range() == null) {
            select.add("MAX(bi_snapshot_day) AS bi_snapshot_day");
        }
        sql.add(String.join(", ", select)).add(" FROM " + b);
        if (!keys.isEmpty()) {
            sql.add(" GROUP BY " + String.join(", ", keys));
        }
        return sql.add(")");
    }

    private Sql branch(
            Ctx ctx, Branch br, List<String> cols, List<BoundDim> dims, @Nullable String grain) {
        Dataset ds = br.dataset();
        DatasetField timeField = ctx.spec().allRecords() ? null : timeField(ds, br.timeField());
        Set<String> aliases = new LinkedHashSet<>();
        if (timeField != null) {
            aliases.addAll(timeField.uses());
        }
        List<String> groupBy = new ArrayList<>();
        Sql select = new Sql().add("SELECT ");
        List<Sql> items = new ArrayList<>();
        for (BoundDim d : dims) {
            DatasetField f = ds.fieldForDimension(d.dim().key()).orElseThrow();
            aliases.addAll(f.uses());
            groupBy.add(f.expr());
            items.add(new Sql().add(f.expr() + " AS " + d.column()));
        }
        if (grain != null) {
            // Detail rows keep the exact time; grouped rows are per calendar day or longer.
            String day =
                    ctx.query().detailRows()
                            ? timeField.expr()
                            : TimeColumn.day(timeField, timeField.expr(), ctx.dialect());
            String bucket = ctx.dialect().bucket(day, grain);
            groupBy.add(bucket);
            items.add(new Sql().add(bucket + " AS period"));
        }
        Map<String, BoundMetric> here = new LinkedHashMap<>();
        br.metrics().forEach(m -> here.put(m.column() + br.suffix(), m));
        for (String c : cols) {
            BoundMetric m = here.get(c);
            if (m == null) {
                items.add(
                        new Sql().add("CAST(NULL AS " + ctx.dialect().doubleType() + ") AS " + c));
            } else if (ctx.query().detailRows()) {
                var agg = java.util.Objects.requireNonNull(m.caliber().aggregation());
                var field = ds.field(agg.field()).orElseThrow();
                aliases.addAll(field.uses());
                items.add(new Sql().add(field.expr() + " AS " + c));
            } else {
                items.add(
                        ctx.exact()
                                ? MeasureSql.measure(ctx, ds, m.caliber(), aliases).add(" AS " + c)
                                : new Sql()
                                        .add("CAST(")
                                        .add(MeasureSql.measure(ctx, ds, m.caliber(), aliases))
                                        .add(" AS " + ctx.dialect().doubleType() + ") AS " + c));
            }
        }
        boolean latest = ctx.spec().range() == null;
        if (latest) {
            items.add(SnapshotDay.output(timeField, ctx.dialect()));
        }
        for (int i = 0; i < items.size(); i++) {
            select.add(i == 0 ? "" : ", ").add(items.get(i));
        }
        Sql where = new Sql().add(" WHERE ").add(dateFilter(ctx, br, timeField));
        FilterNode filters = ctx.query().filters();
        if (filters != null) {
            where.add(" AND ").add(filter(ctx, filters, ds, aliases));
        }
        List<RowFilter> rowFilters = permissions.rowFilters(ctx.model(), ds, ctx.scope());
        for (RowFilter rf : rowFilters) {
            where.add(" AND ").add(RowFilterSql.of(rf, aliases, ctx.dialect()));
        }
        // 按其他时间字段筛选时无法判断日期属于哪一段，读取全部分段。
        Period switched = partitionWindow(br, timeField, latest);
        var nonAdditive = NonAdditiveSql.find(br);
        if (latest) {
            SnapshotDay.restrict(ctx, br, timeField, where, aliases, select.text());
        } else if (br.lastValue() && nonAdditive == null) {
            where.add(" AND ")
                    .add(
                            lastValueOnly(
                                    ctx, ds, timeField, br.period(), switched, grain, rowFilters));
        }
        String usedIn = select.text() + where.text() + String.join(", ", groupBy);
        Sql sql =
                NonAdditiveSql.attach(
                        new NonAdditiveSql.AttachArgs(
                                ctx, br, select, aliases, timeField, switched, dims, grain, where,
                                usedIn));
        if (!groupBy.isEmpty() && !ctx.query().detailRows()) {
            sql.add(" GROUP BY " + String.join(", ", groupBy));
        }
        return sql;
    }

    private static @Nullable Period partitionWindow(
            Branch br, @Nullable DatasetField tf, boolean latest) {
        return !latest && tf != null && CaliberTimeline.switchesOn(br.dataset(), tf)
                ? br.period()
                : null;
    }

    private static Sql dateFilter(Ctx ctx, Branch br, @Nullable DatasetField tf) {
        if (tf == null) {
            return new Sql().add("1 = 1");
        }
        if (ctx.spec().range() == null) {
            return TimeColumn.within(tf, tf.expr(), null, br.period().end(), ctx.dialect());
        }
        return TimeColumn.inPeriod(tf, tf.expr(), br.period(), ctx.dialect());
    }

    static DatasetField timeField(Dataset ds, String key) {
        DatasetField f =
                ds.field(key)
                        .orElseThrow(() ->
                                new BiException(
                                        ErrorCode.INCOMPATIBLE_GRAIN,
                                        "Time field " + key + " is not on dataset " + ds.key(),
                                        Map.of("dataset", ds.key(), "field", key)));
        if (f.semanticType() != SemanticType.TIME) {
            throw new BiException(ErrorCode.INVALID_QUERY, key + " is not a time field");
        }
        return f;
    }

    /** Semi-additive metrics keep only the last day with data in each period. */
    private static Sql lastValueOnly(
            Ctx ctx,
            Dataset ds,
            DatasetField tf,
            Period p,
            @Nullable Period switched,
            @Nullable String grain,
            List<RowFilter> rfs) {
        if (!tf.alias().equals(ds.baseAlias())) {
            throw new BiException(
                    ErrorCode.INVALID_QUERY,
                    "Semi-additive metrics need the time field on the base table");
        }
        String col = tf.expr().substring(tf.expr().indexOf('.') + 1);
        Set<String> subAliases = new LinkedHashSet<>(List.of(ds.baseAlias()));
        String subTime = rfs.isEmpty() ? "x." + col : tf.expr();
        Sql subWhere = new Sql().add(TimeColumn.inPeriod(tf, subTime, p, ctx.dialect()));
        rfs.forEach(
                rf -> subWhere.add(" AND ").add(RowFilterSql.of(rf, subAliases, ctx.dialect())));
        String subDay = TimeColumn.day(tf, subTime, ctx.dialect());
        Sql subFrom =
                rfs.isEmpty()
                        ? CaliberTimeline.resolveTableFamilySource(
                                        ds, switched, Set.of(col), ctx.dialect())
                                .add(" x")
                        : BaseTables.from(
                                ds,
                                subAliases,
                                switched,
                                subWhere.text() + " " + subDay,
                                ctx.dialect());
        Sql sql =
                new Sql()
                        .add(
                                TimeColumn.day(tf, tf.expr(), ctx.dialect())
                                        + " IN (SELECT MAX("
                                        + subDay
                                        + ") FROM ")
                        .add(subFrom)
                        .add(" WHERE ")
                        .add(subWhere);
        if (grain != null) {
            sql.add(" GROUP BY " + ctx.dialect().bucket(subDay, grain));
        }
        return sql.add(")");
    }

    // ---------------------------------------------------------------- filters

    private Sql filter(Ctx ctx, FilterNode n, Dataset ds, Set<String> aliases) {
        if (!n.isLeaf()) {
            boolean and = n.and() != null;
            List<FilterNode> children = and ? n.and() : n.or();
            Sql sql = new Sql().add("(");
            for (int i = 0; i < java.util.Objects.requireNonNull(children).size(); i++) {
                sql.add(i == 0 ? "" : and ? " AND " : " OR ")
                        .add(filter(ctx, children.get(i), ds, aliases));
            }
            return sql.add(")");
        }
        if (n.comparesFields()) {
            return FieldComparison.compile(ctx, n, ds, permissions, aliases);
        }
        String name = java.util.Objects.requireNonNull(n.field());
        DatasetField f = ds.field(name).orElse(null);
        Dimension dim = null;
        if (f == null || f.dimension() != null) {
            dim =
                    f == null
                            ? binder.dimensionOrNull(ctx.model(), name, ctx.scope())
                            : ctx.model().dimension(f.dimension()).orElse(null);
            if (dim != null) {
                Dimension bound = dim;
                permissions.requireDomain(
                        ctx.model(), dim.domain(), ctx.scope(), "dimension " + dim.key());
                f =
                        ds.fieldForDimension(dim.key())
                                .orElseThrow(() -> incompatible(ds, bound.key(), ctx.model()));
            }
        }
        if (f == null) {
            throw new BiException(
                    ErrorCode.UNKNOWN_FIELD,
                    "Filter field " + name + " is not on dataset " + ds.key(),
                    Map.of("field", name, "dataset", ds.key()));
        }
        permissions.requireField(ds, f, ctx.scope());
        aliases.addAll(f.uses());
        List<Object> values = Predicates.values(n.value(), dim, f);
        return Predicates.predicate(
                f.expr(), java.util.Objects.requireNonNull(n.op()), values, ctx.dialect());
    }

    // ---------------------------------------------------------------- final select

    private Sql finalSelect(
            Ctx ctx,
            String m,
            List<BoundMetric> metrics,
            List<BoundDim> dims,
            @Nullable String grain,
            List<OutputColumn> out,
            boolean detail,
            int limit) {
        OutputExpressions expressions =
                OutputExpressions.of(
                        ctx.query(),
                        ctx.spec(),
                        ctx.time(),
                        m,
                        metrics,
                        dims,
                        grain,
                        detail,
                        ctx.dialect());
        Map<String, String> exprs = expressions.columns();
        List<String> items = new ArrayList<>();
        for (OutputColumn c : out) {
            items.add(exprs.get(c.name()) + " AS " + c.name());
        }
        if (ctx.spec().range() == null) {
            items.add(m + ".bi_snapshot_day AS bi_snapshot_day");
        }
        Sql sql =
                new Sql()
                        .add(
                                "SELECT "
                                        + String.join(", ", items)
                                        + " FROM "
                                        + expressions.source());
        FilterNode having = ctx.query().having();
        if (having != null) {
            sql.add(" WHERE ").add(ResultClauses.having(ctx, having, exprs, metrics));
        }
        if (detail) {
            boolean repeat = ctx.dialect().ordersByExpression();
            sql.add(
                    ctx.dialect()
                            .page(
                                    ResultClauses.orderBy(
                                            ctx, out, dims, repeat ? exprs : Map.of(), exprs),
                                    limit));
        }
        return sql;
    }

    // ---------------------------------------------------------------- lineage

    /** 用户此刻的权限指纹，和编译结果中记录的 {@code aclFingerprint} 用同一算法。 */
    public String accessFingerprint(SemanticModel model, Scope scope) {
        return permissions.fingerprint(model, scope);
    }

    private String fingerprint(
            SemanticQuery q, List<BoundMetric> metrics, List<BoundDim> dims, ResolvedTime time) {
        Map<String, Object> canon = new TreeMap<>();
        canon.put("metrics", metrics.stream().map(m -> m.caliber().id()).toList());
        canon.put("dimensions", dims.stream().map(BoundDim::column).toList());
        canon.put("filters", q.filters() == null ? "" : canonical.writeValueAsString(q.filters()));
        canon.put("having", q.having() == null ? "" : canonical.writeValueAsString(q.having()));
        canon.put("derived", canonical.writeValueAsString(q.derived()));
        TimeSpec spec = q.time();
        canon.put(
                "time",
                spec != null && spec.allRecords()
                        ? "all_records"
                        : canonical.writeValueAsString(time));
        String grain = spec == null ? null : spec.grain();
        canon.put("grain", grain == null ? "" : grain);
        canon.put("order", canonical.writeValueAsString(q.orderBy()));
        Integer limit = q.limit();
        canon.put("limit", limit == null ? Integer.valueOf(0) : limit);
        canon.put("rollup", q.effectiveOptions().rollup());
        return Hashing.shortSha256(canonical.writeValueAsString(canon));
    }
}
