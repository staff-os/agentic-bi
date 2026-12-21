package io.staffos.analysis;

import io.staffos.analysis.AnalysisLayout.Calculation;
import io.staffos.analysis.AnalysisLayout.LayoutTime;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.QueryResult;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** 分析级字段只引用已选指标。固定粒度和小计重新编译指标，保留筛选与当前身份。 */
public final class AnalysisCalculations {
  public record PivotSummary(List<String> keys, List<Map<String, Object>> rows) {}

  private static final Set<String> OPS =
      Set.of(
          "sum", "avg", "min", "max", "count", "running", "moving", "rank", "lag", "share",
          "fixed");
  private final QueryService queries;
  private final Scope scope;
  private final AnalysisLayout layout;
  private final Map<List<String>, PivotSummary> groups = new HashMap<>();

  AnalysisCalculations(QueryService queries, Scope scope, AnalysisLayout layout) {
    this.queries = queries;
    this.scope = scope;
    this.layout = layout;
  }

  static void validate(AnalysisLayout l) {
    if (l.calculations().size() > 10) {
      throw invalid("每份分析最多 10 个计算字段");
    }
    if (l.total() && l.column() != null && !l.conditions().isEmpty()) {
      throw invalid("按指标条件筛选后无法重新计算交叉表小计，请取消合计或移除指标条件");
    }
    var labels = new HashSet<String>();
    var allowed = new HashSet<>(l.dimensions());
    if (l.time().grain() != null) {
      allowed.add(AnalysisLayout.PERIOD);
    }
    for (var c : l.calculations()) {
      if (c.label() == null
          || c.label().isBlank()
          || c.label().length() > 60
          || !labels.add(c.label().strip())) {
        throw invalid("请填写唯一的计算字段名称，最多 60 字");
      }
      if (c.op() == null || !OPS.contains(c.op()) || !l.metrics().contains(c.metric())) {
        throw invalid("计算方式无效或引用了未选择的指标");
      }
      if (!allowed.containsAll(c.by()) || new HashSet<>(c.by()).size() != c.by().size()) {
        throw invalid("分组只能使用当前分析中的维度或时间");
      }
      Integer n = c.window();
      if (!validWindow(n)) {
        throw invalid("窗口长度范围为 1 至 100");
      }
      if (c.op().equals("fixed") && !l.conditions().isEmpty()) {
        throw invalid("固定粒度计算请使用维度筛选，不能同时设置指标条件");
      }
    }
  }

  private static boolean validWindow(@Nullable Integer n) {
    return n == null || n >= 1 && n <= 100;
  }

  private static BiException invalid(String text) {
    return new BiException(ErrorCode.INVALID_REQUEST, text);
  }

  public AnalysisService.AnalysisRun run(SemanticQuery q) {
    var raw = queries.analysisPage(q, scope);
    List<Map<String, Object>> rows = new ArrayList<>();
    raw.rows().forEach(r -> rows.add(new LinkedHashMap<>(r)));
    var columns = new ArrayList<>(raw.columns());
    for (var c : layout.calculations()) {
      String key = "calc_" + columns.size();
      while (hasKey(columns, key)) {
        key = "_" + key;
      }
      OutputColumn source =
          raw.columns().stream()
              .filter(x -> x.name().equals(c.metric()) && "metric".equals(x.role()))
              .findFirst()
              .orElseThrow(() -> invalid("无法定位计算指标"));
      boolean scalar = Set.of("rank", "count", "share").contains(c.op());
      columns.add(
          new OutputColumn(
              key,
              "derived",
              "analysis:" + c.op(),
              c.label(),
              null,
              scalar ? null : source.unit(),
              "share".equals(c.op()) ? "percent" : scalar ? "number" : source.format(),
              null));
      calculate(rows, c, key);
    }
    var result =
        new QueryResult(
            raw.status(),
            columns,
            rows,
            raw.total(),
            raw.rowCount(),
            raw.truncated(),
            raw.resultId(),
            raw.lineage(),
            raw.warnings(),
            raw.cached(),
            raw.sql(),
            raw.freshness());
    return new AnalysisService.AnalysisRun(q, result, pivot());
  }

  private static boolean hasKey(List<OutputColumn> columns, String key) {
    return columns.stream().anyMatch(c -> c.name().equals(key));
  }

  private List<PivotSummary> pivot() {
    String col = layout.column();
    if (col == null || !layout.total()) {
      return List.of();
    }
    List<String> rowKeys = new ArrayList<>(layout.rows());
    if (layout.time().grain() != null) {
      rowKeys.add(AnalysisLayout.PERIOD);
    }
    List<PivotSummary> out = new ArrayList<>();
    for (int i = 0; i <= rowKeys.size(); i++) {
      List<String> level = new ArrayList<>(rowKeys.subList(0, i));
      out.add(group(List.copyOf(level)));
      if (i < rowKeys.size()) {
        level.add(col);
        out.add(group(List.copyOf(level)));
      }
    }
    return out;
  }

  private PivotSummary group(List<String> keys) {
    return groups.computeIfAbsent(
        keys,
        k -> {
          var time =
              new LayoutTime(
                  k.contains(AnalysisLayout.PERIOD) ? layout.time().grain() : null,
                  layout.time().range(),
                  null);
          var dims = k.stream().filter(x -> !AnalysisLayout.PERIOD.equals(x)).toList();
          var grouped =
              new AnalysisLayout(
                  layout.dataset(),
                  layout.metrics(),
                  dims,
                  null,
                  time,
                  layout.filters(),
                  List.of(),
                  null,
                  1000,
                  false,
                  "table",
                  java.util.List.of());
          var r = queries.analysisPage(LayoutQueries.toQuery(grouped), scope);
          if (r.truncated()) {
            throw invalid("分组数量达到上限，请缩小筛选范围后再计算");
          }
          return new PivotSummary(k, r.rows());
        });
  }

  private static List<Object> tuple(Map<String, Object> row, List<String> keys) {
    return keys.stream().map(row::get).toList();
  }

  private void calculate(List<Map<String, Object>> rows, Calculation c, String key) {
    if ("fixed".equals(c.op())) {
      var lookup = new HashMap<List<Object>, Object>();
      for (var row : group(c.by()).rows()) {
        lookup.put(tuple(row, c.by()), row.get(c.metric()));
      }
      for (var row : rows) {
        row.put(key, lookup.get(tuple(row, c.by())));
      }
      return;
    }
    var partitions = new LinkedHashMap<List<Object>, List<Map<String, Object>>>();
    for (var row : rows) {
      partitions.computeIfAbsent(tuple(row, c.by()), ignored -> new ArrayList<>()).add(row);
    }
    for (var part : partitions.values()) {
      var values = part.stream().map(row -> number(row.get(c.metric()))).toList();
      var sorted =
          values.stream()
              .filter(java.util.Objects::nonNull)
              .sorted(java.util.Comparator.reverseOrder())
              .toList();
      BigDecimal sum = sorted.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
      BigDecimal running = BigDecimal.ZERO;
      int n = java.util.Objects.requireNonNullElse(c.window(), 3);
      for (int i = 0; i < part.size(); i++) {
        BigDecimal v = values.get(i);
        if (v != null) {
          running = running.add(v);
        }
        Object value =
            switch (c.op()) {
              case "sum" -> sorted.isEmpty() ? null : sum;
              case "count" -> sorted.size();
              case "avg" -> divide(sum, BigDecimal.valueOf(sorted.size()));
              case "max" -> sorted.isEmpty() ? null : sorted.getFirst();
              case "min" -> sorted.isEmpty() ? null : sorted.getLast();
              case "running" -> v == null ? null : running;
              case "rank" -> v == null ? null : sorted.indexOf(v) + 1;
              case "lag" -> i == 0 ? null : values.get(i - 1);
              case "moving" -> mean(values.subList(Math.max(0, i + 1 - n), i + 1));
              case "share" -> v == null ? null : divide(v, sum);
              default -> throw invalid("未知计算方式");
            };
        part.get(i).put(key, value);
      }
    }
  }

  private static @Nullable BigDecimal number(Object value) {
    return value instanceof Number n ? new BigDecimal(n.toString()).stripTrailingZeros() : null;
  }

  private static @Nullable BigDecimal mean(List<BigDecimal> values) {
    var present = values.stream().filter(java.util.Objects::nonNull).toList();
    return divide(
        present.stream().reduce(BigDecimal.ZERO, BigDecimal::add),
        BigDecimal.valueOf(present.size()));
  }

  private static @Nullable BigDecimal divide(BigDecimal value, BigDecimal divisor) {
    return divisor.signum() == 0 ? null : value.divide(divisor, MathContext.DECIMAL64);
  }
}
