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
      Map<String, MaskPattern> masks) {}

  Built build(Input in) {
    List<MetricTrace> metrics = buildMetrics(in);
    Map<String, FieldTrace> fields = new LinkedHashMap<>();
    addMeasureAndCaliberFields(in, fields);
    addTimeFields(in, fields);
    addDimensionFields(in, fields);
    addQueryFilterFields(in, fields);
    List<String> rowFilters = new ArrayList<>();
    addRowPolicyFields(in, fields, rowFilters);
    List<String> masked = buildMaskedFields(in);
    return new Built(
        List.copyOf(metrics),
        List.copyOf(fields.values()),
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
        ds.baseLabel(),
        summary,
        formula(c, ds),
        fieldLabel(tfKey, ds, in.model()),
        c.additivity().name(),
        c.approver(),
        List.of());
  }

  private void addMeasureAndCaliberFields(Input in, Map<String, FieldTrace> fields) {
    for (BoundMetric m : in.computed()) {
      Dataset ds = m.dataset();
      MetricCaliber c = m.caliber();
      if (c.isRatio()) {
        addAggField(fields, ds, Objects.requireNonNull(c.numerator()), m.label() + " · 分子", in);
        addAggField(fields, ds, Objects.requireNonNull(c.denominator()), m.label() + " · 分母", in);
      } else {
        Aggregation single = c.aggregation();
        if (single != null) {
          addAggField(fields, ds, single, m.label() + " (" + c.id() + ")", in);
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
                        formatFilter(ff.op(), ff.values()) + "（" + m.label() + " 口径内置）",
                        false)));
      }
    }
  }

  private void addAggField(
      Map<String, FieldTrace> fields, Dataset ds, Aggregation a, String tag, Input in) {
    ds.field(a.field())
        .ifPresent(df -> {
          String fn = aggSql(a, df);
          putField(fields, fieldTrace("METRIC", ds, df, in.model(), fn + " · " + tag, false));
        });
  }

  private void addTimeFields(Input in, Map<String, FieldTrace> fields) {
    StringBuilder rule = new StringBuilder();
    rule.append(in.time().start()).append(" ~ ").append(in.time().end());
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
          .ifPresent(df -> putField(fields, fieldTrace("TIME", ds, df, in.model(), text, false)));
    }
  }

  private void addDimensionFields(Input in, Map<String, FieldTrace> fields) {
    for (Dataset ds : in.datasets()) {
      for (BoundDim d : in.dims()) {
        ds.fieldForDimension(d.dim().key())
            .ifPresent(df -> {
              boolean isMasked = in.masks().containsKey(d.column());
              String rule = isMasked ? "分组维度 · 输出已脱敏" : "分组维度";
              putField(fields, fieldTrace("DIMENSION", ds, df, in.model(), rule, isMasked));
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
              fields, fieldTrace("ROW_POLICY", ds, ri.field(), in.model(), policyRule(ri), false));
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
        putField(fields, fieldTrace("ROW_POLICY", ds, ri.field(), model, policyRule(ri), false));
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
      String role, Dataset ds, DatasetField df, SemanticModel model, String rule, boolean masked) {
    String table = ds.baseLabel();
    String joinInfo = null;
    String alias = df.alias();
    if (!alias.isEmpty() && !alias.equals(ds.baseAlias())) {
      for (Dataset.Join j : ds.joins()) {
        if (j.alias().equals(alias)) {
          table = j.table();
          joinInfo =
              (j.type() == JoinType.LEFT ? "LEFT JOIN " : "JOIN ") + j.table() + " ON " + j.on();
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
        df.calculated(),
        joinInfo,
        rule,
        masked);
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
            + trace.rule();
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
