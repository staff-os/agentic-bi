package io.staffos.query.compile;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.compile.SemanticCompiler.BoundDim;
import io.staffos.query.compile.SemanticCompiler.BoundMetric;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.Derived;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.time.ResolvedTime;
import io.staffos.semantic.model.Enums.Additivity;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * SQL of every output column over the merged metric rows.
 *
 * @param columns expression by column name
 * @param source what the final SELECT reads: the merged rows, extended with window columns when a
 *     calculation needs all groups
 */
record OutputExpressions(Map<String, String> columns, String source) {
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{0,62}");

  /**
   * @param m name of the merged rows
   * @param detail false for the total row
   */
  static OutputExpressions of(
      SemanticQuery q,
      TimeSpec spec,
      ResolvedTime time,
      String m,
      List<BoundMetric> metrics,
      List<BoundDim> dims,
      @Nullable String grain,
      boolean detail,
      Dialect dialect) {
    Map<String, String> exprs = new LinkedHashMap<>();
    for (BoundDim d : dims) {
      exprs.put(d.column(), detail ? m + "." + d.column() : dialect.nullText());
    }
    if (grain != null) {
      exprs.put("period", detail ? m + ".period" : dialect.nullDate());
    }
    Double fill = q.effectiveOptions().nullFill();
    for (BoundMetric bm : metrics) {
      String col = MetricBinding.value(bm, m, "");
      exprs.put(bm.column(), fill == null ? col : "COALESCE(" + col + ", " + fill + ")");
    }
    Map<String, String> windows = new TreeMap<>();
    // 没有分组时，各期之间互相比较，例如高于平均值的几天。
    boolean perPeriod = detail && grain != null && !dims.isEmpty();
    derived(q, time, m, metrics, detail && grain != null, perPeriod, exprs, windows);
    for (String c : spec.compare()) {
      for (BoundMetric bm : metrics) {
        String cur = MetricBinding.value(bm, m, "");
        String prev = MetricBinding.value(bm, m, "__prev_" + c);
        if (OutputColumns.usesDiff(bm)) {
          exprs.put(bm.column() + "_" + c + "_diff", "(" + cur + " - " + prev + ")");
        } else {
          exprs.put(bm.column() + "_" + c, "(" + cur + " / NULLIF(" + prev + ", 0) - 1)");
        }
        exprs.put(bm.column() + "_" + c + "_prev", prev);
      }
    }
    if (windows.isEmpty()) {
      return new OutputExpressions(exprs, m);
    }
    StringBuilder source = new StringBuilder("(SELECT " + m + ".*");
    windows.forEach((name, sql) -> source.append(", ").append(sql).append(" AS ").append(name));
    return new OutputExpressions(exprs, source + " FROM " + m + ") " + m);
  }

  private static void derived(
      SemanticQuery q,
      ResolvedTime time,
      String m,
      List<BoundMetric> metrics,
      boolean byPeriod,
      boolean perPeriod,
      Map<String, String> exprs,
      Map<String, String> windows) {
    Map<String, String> all = metricNames(metrics);
    Map<String, String> atomic = new LinkedHashMap<>(all);
    metrics.stream()
        .filter(bm -> bm.caliber().isComposite())
        .forEach(bm -> atomic.values().removeIf(bm.column()::equals));
    for (Derived d : q.derived()) {
      if (!NAME.matcher(d.name()).matches() || exprs.containsKey(d.name())) {
        throw new BiException(
            ErrorCode.INVALID_QUERY, "derived name " + d.name() + " is invalid or taken");
      }
      Ratio ratio = Ratio.parse(d.expr(), metrics);
      if (ratio != null) {
        exprs.put(d.name(), ratio.sql(m));
        continue;
      }
      Calculation c = Calculation.parse(d.expr());
      if (c == null) {
        exprs.put(d.name(), new ExpressionCompiler(d.expr(), atomic, m).compile());
        continue;
      }
      BoundMetric bm = metric(c.metric(), metrics);
      check(c, bm, byPeriod);
      TimeSpec spec = q.time();
      List<String> compared = spec == null ? List.of() : spec.compare();
      if (c.kind() == Calculation.Kind.CHANGE && compared.size() != 1) {
        throw new BiException(ErrorCode.INVALID_QUERY, "变化量需要且只能指定一种对比方式");
      }
      String before =
          compared.isEmpty() ? "" : MetricBinding.value(bm, m, "__prev_" + compared.getFirst());
      String value = MetricBinding.value(bm, m, "");
      windows.putAll(
          c.windows(value, perPeriod ? "PARTITION BY " + m + ".period" : "", bm.column()));
      long days = time.end().toEpochDay() - time.start().toEpochDay() + 1;
      exprs.put(d.name(), c.sql(value, before, m, bm.column(), days));
    }
  }

  /** The metric a calculation is over, by key or display name. */
  static BoundMetric metric(String name, List<BoundMetric> metrics) {
    return metrics.stream()
        .filter(bm -> bm.column().equals(name) || bm.label().equals(name))
        .findFirst()
        .orElseThrow(() ->
            new BiException(
                ErrorCode.INVALID_QUERY, "derived: '" + name + "' is not a metric of this query"));
  }

  /** 比率不能相加，占比、日均和平均值对它没有意义；期末值沿时间也不能相加。 */
  private static void check(Calculation c, BoundMetric bm, boolean byPeriod) {
    Additivity a = bm.caliber().additivity();
    boolean sums =
        !bm.caliber().isComposite() && !bm.caliber().isRatio() && a != Additivity.NON_ADDITIVE;
    boolean ok =
        switch (c.kind()) {
          case SHARE, VS_AVERAGE -> sums;
          case DAILY -> sums && a == Additivity.ADDITIVE;
          case RANK_TOP, RANK_BOTTOM, CHANGE -> true;
        };
    if (!ok) {
      throw new BiException(
          ErrorCode.INVALID_QUERY,
          bm.label() + "不能相加，不能计算" + c.label(""),
          Map.of("metric", bm.metric().key()));
    }
    if (byPeriod && c.kind() == Calculation.Kind.DAILY) {
      throw new BiException(ErrorCode.INVALID_QUERY, "日均值按整段时间计算，不能再按时间拆分");
    }
  }

  /** 占比、平均值和排名取决于能看到哪些分组，提醒用户比较的范围。 */
  static void warn(SemanticQuery q, List<String> warnings) {
    boolean across =
        q.derived().stream()
            .map(d -> Calculation.parse(d.expr()))
            .anyMatch(c -> c != null && c.acrossGroups());
    if (across) {
      warnings.add("占比、平均值和排名按当前筛选条件和你有权查看的数据计算");
    }
  }

  /** Metric names usable in expressions: column keys and display aliases. */
  static Map<String, String> metricNames(List<BoundMetric> metrics) {
    Map<String, String> names = new LinkedHashMap<>();
    for (BoundMetric bm : metrics) {
      names.put(bm.column(), bm.column());
      names.put(bm.label(), bm.column());
    }
    return names;
  }
}
