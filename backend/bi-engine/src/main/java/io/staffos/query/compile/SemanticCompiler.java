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
import io.staffos.query.protocol.SemanticQuery.OrderBy;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.time.ResolvedTime;
import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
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
 * Compiles {@code sq/1} queries to SQL.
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
  public record Limits(int defaultLimit, int maxLimit) {}

  public SemanticCompiler(PermissionEngine permissions, TimeResolver timeResolver) {
    this.permissions = permissions;
    this.timeResolver = timeResolver;
    this.lineageBuilder = new LineageBuilder(binder, permissions);
  }

  /** The day relative periods are counted from. */
  public java.time.LocalDate today() {
    return timeResolver.today();
  }

  /** The dates a range covers today. */
  public Period period(TimeSpec.TimeRange range) {
    ResolvedTime t = timeResolver.resolve(new TimeSpec(null, null, range, null, null, null));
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
      Period period,
      String suffix,
      List<BoundMetric> metrics) {}

  /**
   * Compiles a query for a user. Whatever model is passed in, only shared objects and those of the
   * user's tenant exist here; no role, administrators included, reaches another tenant's.
   */
  public CompiledQuery compile(SemanticQuery q, SemanticModel source, Scope scope, Limits limits) {
    SemanticModel model = source.forTenant(scope.tenant());
    List<String> warnings = new ArrayList<>();
    MetricBinding.Bound bound = metricBinding.bind(q, model, scope, warnings);
    List<BoundMetric> metrics = bound.visible();
    List<BoundMetric> computed = bound.computed();
    List<BoundDim> dims = bindDims(q, model, scope);
    Map<String, Dataset> datasets = datasets(q, computed);
    String dataSource = dataSource(datasets);
    Map<String, MaskPattern> masks =
        checkCoverage(model, scope, datasets.values(), metrics, computed, dims);
    TimeSpec asked = q.time();
    TimeSpec spec = asked == null ? new TimeSpec(null, null, null, List.of(), null, null) : asked;
    if (spec.range() == null) {
      warnings.add("未指定时间范围，默认查询近 30 天");
    }
    ResolvedTime time = timeResolver.resolve(spec);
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
    Ctx ctx = new Ctx(model, scope, dialect, spec, time, grain, q, masks.keySet());
    List<Branch> branches = branches(computed, spec, time);
    List<String> cols = metricColumns(computed, spec);
    List<OutputColumn> out = OutputColumns.outputColumns(metrics, dims, grain, q, spec);
    boolean total =
        "total".equals(q.effectiveOptions().rollup()) && (!dims.isEmpty() || grain != null);
    if (q.detailRows()) {
      DetailQueries.validate(q, branches, metrics, masks);
    }
    Sql sql = assemble(ctx, branches, cols, metrics, dims, limit, total, out);
    for (BoundMetric m : metrics) {
      if (total && m.caliber().additivity() == Additivity.NON_ADDITIVE) {
        warnings.add(m.metric().key() + " 为不可加指标，合计行已按口径重新计算");
      }
      if (m.caliber().additivity() == Additivity.SEMI_ADDITIVE) {
        warnings.add(m.metric().key() + " 为半可加指标，沿时间取期末值");
      }
    }
    OutputExpressions.warn(q, warnings);
    List<BoundMetric> all = new ArrayList<>(metrics);
    all.addAll(computed);
    List<String> caliberIds = all.stream().map(m -> m.caliber().id()).distinct().toList();
    String acl = permissions.fingerprint(model, scope);
    String fingerprint = fingerprint(q, all, dims, time);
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
                masks));
    return new CompiledQuery(
        q,
        dataSource,
        dialect,
        sql.text(),
        sql.params(),
        out,
        caliberIds,
        List.copyOf(datasets.keySet()),
        time,
        limit,
        total,
        warnings,
        fingerprint,
        Hashing.shortSha256(sql.text() + "|" + sql.params()),
        acl,
        model.version(),
        masks,
        trace.metrics(),
        trace.fields(),
        trace.rowFilters(),
        trace.maskedFields());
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
              ErrorCode.INVALID_QUERY, level.key() + " is not a level under " + d.key());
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
          "Metrics come from different data sources " + sources + "; query them separately",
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
      permissions.requireDomain(model, m.metric().domain(), scope, "metric " + m.metric().key());
    }
    for (BoundMetric m : computed) {
      permissions.requireDomain(model, m.metric().domain(), scope, "metric " + m.metric().key());
      for (Aggregation a : aggregations(m.caliber())) {
        permissions.requireField(m.dataset(), m.dataset().field(a.field()).orElseThrow(), scope);
      }
    }
    Map<String, MaskPattern> masks = new LinkedHashMap<>();
    for (Dataset ds : datasets) {
      permissions.requireDomain(model, ds.domain(), scope, "dataset " + ds.key());
      for (BoundDim d : dims) {
        permissions.requireDomain(model, d.dim().domain(), scope, "dimension " + d.dim().key());
        DatasetField f =
            ds.fieldForDimension(d.dim().key())
                .orElseThrow(() -> incompatible(ds, d.dim().key(), model));
        MaskPattern mask = permissions.access(ds, f, scope);
        if (mask != null) {
          masks.putIfAbsent(d.column(), mask);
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
        Map.of("dimension", dimension, "dataset", ds.key(), "availableDimensions", available));
  }

  private static List<Aggregation> aggregations(MetricCaliber c) {
    List<Aggregation> out = new ArrayList<>();
    for (Aggregation a : java.util.Arrays.asList(c.aggregation(), c.numerator(), c.denominator())) {
      if (a != null) {
        out.add(a);
      }
    }
    return out;
  }

  // ---------------------------------------------------------------- planning

  private static List<Branch> branches(List<BoundMetric> metrics, TimeSpec spec, ResolvedTime t) {
    Map<String, Period> periods = new LinkedHashMap<>();
    periods.put("", new Period(t.start(), t.end()));
    t.compare().forEach((name, p) -> periods.put("__prev_" + name, p));
    List<Branch> out = new ArrayList<>();
    for (var period : periods.entrySet()) {
      Map<String, List<BoundMetric>> groups = new LinkedHashMap<>();
      for (BoundMetric m : metrics) {
        String timeField = spec.field() == null ? m.caliber().timeField() : spec.field();
        boolean last = m.caliber().additivity() == Additivity.SEMI_ADDITIVE;
        groups
            .computeIfAbsent(
                m.dataset().key() + "|" + timeField + "|" + last, k -> new ArrayList<>())
            .add(m);
      }
      for (List<BoundMetric> g : groups.values()) {
        BoundMetric first = g.get(0);
        String timeField = spec.field() == null ? first.caliber().timeField() : spec.field();
        boolean last = first.caliber().additivity() == Additivity.SEMI_ADDITIVE;
        out.add(
            new Branch(first.dataset(), timeField, last, period.getValue(), period.getKey(), g));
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
  private record Ctx(
      SemanticModel model,
      Scope scope,
      Dialect dialect,
      TimeSpec spec,
      ResolvedTime time,
      @Nullable String grain,
      SemanticQuery query,
      Set<String> masked) {}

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
      sql.add("m AS (").add(branch(ctx, branches.getFirst(), cols, dims, null)).add(")");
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
    String order = orderBy(ctx, out, dims, Map.of());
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
    sql.add(String.join(", ", select)).add(" FROM " + b);
    if (!keys.isEmpty()) {
      sql.add(" GROUP BY " + String.join(", ", keys));
    }
    return sql.add(")");
  }

  private Sql branch(
      Ctx ctx, Branch br, List<String> cols, List<BoundDim> dims, @Nullable String grain) {
    Dataset ds = br.dataset();
    DatasetField timeField = timeField(ds, br.timeField());
    Set<String> aliases = new LinkedHashSet<>();
    aliases.addAll(timeField.uses());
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
        items.add(new Sql().add("CAST(NULL AS " + ctx.dialect().doubleType() + ") AS " + c));
      } else if (ctx.query().detailRows()) {
        var agg = java.util.Objects.requireNonNull(m.caliber().aggregation());
        var field = ds.field(agg.field()).orElseThrow();
        aliases.addAll(field.uses());
        items.add(new Sql().add(field.expr() + " AS " + c));
      } else {
        items.add(
            new Sql()
                .add("CAST(")
                .add(measure(ctx, ds, m.caliber(), aliases))
                .add(" AS " + ctx.dialect().doubleType() + ") AS " + c));
      }
    }
    for (int i = 0; i < items.size(); i++) {
      select.add(i == 0 ? "" : ", ").add(items.get(i));
    }
    Sql where =
        new Sql()
            .add(" WHERE ")
            .add(TimeColumn.inPeriod(timeField, timeField.expr(), br.period(), ctx.dialect()));
    FilterNode filters = ctx.query().filters();
    if (filters != null) {
      where.add(" AND ").add(filter(ctx, filters, ds, aliases));
    }
    for (RowFilter rf : permissions.rowFilters(ctx.model(), ds, ctx.scope())) {
      where.add(" AND ").add(rowFilter(ctx, rf, aliases));
    }
    if (br.lastValue()) {
      where.add(" AND ").add(lastValueOnly(ctx, ds, timeField, br.period(), grain));
    }
    Sql sql = select.add(" FROM ").add(from(ds, aliases)).add(where);
    if (!groupBy.isEmpty() && !ctx.query().detailRows()) {
      sql.add(" GROUP BY " + String.join(", ", groupBy));
    }
    return sql;
  }

  private static Sql rowFilter(Ctx ctx, RowFilter rf, Set<String> aliases) {
    if (rf instanceof RowFilter.In in) {
      aliases.addAll(in.field().uses());
      return Predicates.inList(in.field().expr(), in.values(), ctx.dialect());
    }
    RowFilter.AnyOf any = (RowFilter.AnyOf) rf;
    if (any.branches().isEmpty()) {
      return new Sql().add("1 = 0");
    }
    Sql or = new Sql().add("(");
    for (int i = 0; i < any.branches().size(); i++) {
      or.add(i == 0 ? "(" : " OR (");
      List<RowFilter.In> branch = any.branches().get(i);
      for (int j = 0; j < branch.size(); j++) {
        RowFilter.In in = branch.get(j);
        aliases.addAll(in.field().uses());
        or.add(j == 0 ? "" : " AND ")
            .add(Predicates.inList(in.field().expr(), in.values(), ctx.dialect()));
      }
      or.add(")");
    }
    return or.add(")");
  }

  private static DatasetField timeField(Dataset ds, String key) {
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

  private static String from(Dataset ds, Set<String> aliases) {
    StringBuilder sb = new StringBuilder(ds.fromSource() + " " + ds.baseAlias());
    for (Dataset.Join j : ds.joins()) {
      if (aliases.contains(j.alias())) {
        sb.append(j.type() == JoinType.LEFT ? " LEFT JOIN " : " JOIN ")
            .append(j.table())
            .append(' ')
            .append(j.alias())
            .append(" ON ")
            .append(j.on());
      }
    }
    return sb.toString();
  }

  /** Semi-additive metrics keep only the last day with data in each period. */
  private static Sql lastValueOnly(
      Ctx ctx, Dataset ds, DatasetField timeField, Period p, @Nullable String grain) {
    if (!timeField.alias().equals(ds.baseAlias())) {
      throw new BiException(
          ErrorCode.INVALID_QUERY, "Semi-additive metrics need the time field on the base table");
    }
    String col = timeField.expr().substring(timeField.expr().indexOf('.') + 1);
    Sql sql =
        new Sql()
            .add(
                TimeColumn.day(timeField, timeField.expr(), ctx.dialect())
                    + " IN (SELECT MAX("
                    + TimeColumn.day(timeField, "x." + col, ctx.dialect())
                    + ") FROM "
                    + ds.fromSource()
                    + " x WHERE ")
            .add(TimeColumn.inPeriod(timeField, "x." + col, p, ctx.dialect()));
    if (grain != null) {
      sql.add(
          " GROUP BY "
              + ctx.dialect().bucket(TimeColumn.day(timeField, "x." + col, ctx.dialect()), grain));
    }
    return sql.add(")");
  }

  private static Sql measure(Ctx ctx, Dataset ds, MetricCaliber c, Set<String> aliases) {
    if (c.isRatio()) {
      return new Sql()
          .add("CAST(")
          .add(agg(ctx, ds, java.util.Objects.requireNonNull(c.numerator()), c, aliases))
          .add(" AS " + ctx.dialect().doubleType() + ") / NULLIF(CAST(")
          .add(agg(ctx, ds, java.util.Objects.requireNonNull(c.denominator()), c, aliases))
          .add(" AS " + ctx.dialect().doubleType() + "), 0)");
    }
    return agg(ctx, ds, java.util.Objects.requireNonNull(c.aggregation()), c, aliases);
  }

  private static Sql agg(Ctx ctx, Dataset ds, Aggregation a, MetricCaliber c, Set<String> aliases) {
    DatasetField f = ds.field(a.field()).orElseThrow();
    aliases.addAll(f.uses());
    Sql value = new Sql();
    if (c.filters().isEmpty()) {
      value.add(f.expr());
    } else {
      value.add("CASE WHEN ");
      for (int i = 0; i < c.filters().size(); i++) {
        FieldFilter ff = c.filters().get(i);
        DatasetField cf = ds.field(ff.field()).orElseThrow();
        aliases.addAll(cf.uses());
        value
            .add(i == 0 ? "" : " AND ")
            .add(Predicates.predicate(cf.expr(), ff.op(), ff.values(), ctx.dialect()));
      }
      value.add(" THEN " + f.expr() + " END");
    }
    String type = ctx.dialect().widen(a.fn(), f);
    return new Sql()
        .add(ctx.dialect().aggregate(a.fn()) + (type.isEmpty() ? "" : "CAST("))
        .add(value)
        .add(type.isEmpty() ? ")" : " AS " + type + "))");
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
        permissions.requireDomain(ctx.model(), dim.domain(), ctx.scope(), "dimension " + dim.key());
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
            ctx.query(), ctx.spec(), ctx.time(), m, metrics, dims, grain, detail, ctx.dialect());
    Map<String, String> exprs = expressions.columns();
    List<String> items = new ArrayList<>();
    for (OutputColumn c : out) {
      items.add(exprs.get(c.name()) + " AS " + c.name());
    }
    Sql sql = new Sql().add("SELECT " + String.join(", ", items) + " FROM " + expressions.source());
    FilterNode having = ctx.query().having();
    if (having != null) {
      sql.add(" WHERE ").add(having(ctx, having, exprs, metrics));
    }
    if (detail) {
      boolean repeat = ctx.dialect().ordersByExpression();
      String order = orderBy(ctx, out, dims, repeat ? exprs : Map.of());
      sql.add(ctx.dialect().page(emptyLast(ctx.query(), out, exprs) + order, limit));
    }
    return sql;
  }

  /** 分母为 0 的分组没有比例，对比期没有数据的分组没有变化。有的数据库把空值排在最前，会被当成最高。 */
  private static String emptyLast(
      SemanticQuery q, List<OutputColumn> out, Map<String, String> exprs) {
    if (q.orderBy().isEmpty()) {
      return "";
    }
    String by = q.orderBy().getFirst().field();
    return out.stream().anyMatch(c -> c.name().equals(by) && OutputColumns.mayBeEmpty(c))
        ? "CASE WHEN " + exprs.get(by) + " IS NULL THEN 1 ELSE 0 END, "
        : "";
  }

  private Sql having(Ctx ctx, FilterNode n, Map<String, String> exprs, List<BoundMetric> metrics) {
    if (!n.isLeaf()) {
      boolean and = n.and() != null;
      List<FilterNode> children = java.util.Objects.requireNonNull(and ? n.and() : n.or());
      Sql sql = new Sql().add("(");
      for (int i = 0; i < children.size(); i++) {
        sql.add(i == 0 ? "" : and ? " AND " : " OR ")
            .add(having(ctx, children.get(i), exprs, metrics));
      }
      return sql.add(")");
    }
    String field = java.util.Objects.requireNonNull(n.field());
    String column = OutputExpressions.metricNames(metrics).getOrDefault(field, field);
    String expr = exprs.get(column);
    if (expr == null
        || ctx.query().dimensions().stream().anyMatch(d -> d.dimension().equals(field))) {
      throw new BiException(
          ErrorCode.INVALID_QUERY,
          "having can only use metric, derived or compare columns; got " + field,
          Map.of("field", field));
    }
    List<Object> values = new ArrayList<>();
    if (n.value() instanceof List<?> l) {
      values.addAll(l);
    } else if (n.value() != null) {
      values.add(n.value());
    }
    return Predicates.predicate(
        expr, java.util.Objects.requireNonNull(n.op()), values, ctx.dialect());
  }

  /**
   * @param exprs what to sort by for a column, when its name alone would not do
   */
  private static String orderBy(
      Ctx ctx, List<OutputColumn> out, List<BoundDim> dims, Map<String, String> exprs) {
    Map<String, String> byName = new LinkedHashMap<>();
    for (OutputColumn c : out) {
      byName.put(c.name(), c.name());
      byName.putIfAbsent(c.label(), c.name());
    }
    List<String> parts = new ArrayList<>();
    for (OrderBy o : ctx.query().orderBy()) {
      String col = byName.get(o.field());
      if (col == null) {
        throw new BiException(
            ErrorCode.INVALID_QUERY,
            "order_by field " + o.field() + " is not a result column",
            Map.of("field", o.field(), "columns", List.copyOf(byName.values())));
      }
      if (ctx.masked().contains(col)) {
        throw new BiException(
            ErrorCode.PERMISSION_DENIED, "该字段已脱敏，不能用于排序。", Map.of("masked", true));
      }
      parts.add(exprs.getOrDefault(col, col) + (o.desc() ? " DESC" : " ASC"));
    }
    if (parts.isEmpty()) {
      if (ctx.grain() != null) {
        parts.add(exprs.getOrDefault("period", "period") + " ASC");
      }
      dims.stream()
          .filter(d -> !ctx.masked().contains(d.column()))
          .forEach(d -> parts.add(exprs.getOrDefault(d.column(), d.column()) + " ASC"));
    }
    return String.join(", ", parts);
  }

  // ---------------------------------------------------------------- lineage

  private String fingerprint(
      SemanticQuery q, List<BoundMetric> metrics, List<BoundDim> dims, ResolvedTime time) {
    Map<String, Object> canon = new TreeMap<>();
    canon.put("metrics", metrics.stream().map(m -> m.caliber().id()).toList());
    canon.put("dimensions", dims.stream().map(BoundDim::column).toList());
    canon.put("filters", q.filters() == null ? "" : canonical.writeValueAsString(q.filters()));
    canon.put("having", q.having() == null ? "" : canonical.writeValueAsString(q.having()));
    canon.put("derived", canonical.writeValueAsString(q.derived()));
    canon.put("time", canonical.writeValueAsString(time));
    TimeSpec spec = q.time();
    String grain = spec == null ? null : spec.grain();
    canon.put("grain", grain == null ? "" : grain);
    canon.put("order", canonical.writeValueAsString(q.orderBy()));
    Integer limit = q.limit();
    canon.put("limit", limit == null ? Integer.valueOf(0) : limit);
    canon.put("rollup", q.effectiveOptions().rollup());
    return Hashing.shortSha256(canonical.writeValueAsString(canon));
  }
}
