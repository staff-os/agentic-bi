package io.staffos.dashboard;

import io.staffos.analysis.AnalysisCalculations.PivotSummary;
import io.staffos.dashboard.DashboardService.PivotData;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.result.QueryResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * 交叉表的行列排布，供 Excel、CSV 和订阅摘要使用，与页面上的交叉表一致（页面实现见 {@code frontend/src/lib/analysis.ts} 的 {@code
 * pivotMatrix}）。小计和合计取自按原口径重算的 {@link PivotSummary}，不对单元格求和。
 *
 * @param corner 行标题列的表头
 * @param headers 数值列的表头，已包含指标名称
 * @param metrics 与表头一一对应的指标列，用于格式化
 * @param lines 数据行、小计行和合计行
 * @param cut 列维度取值是否超过上限
 */
public record PivotTable(
        String corner,
        List<String> headers,
        List<OutputColumn> metrics,
        List<Line> lines,
        boolean cut) {
    /** 列维度最多展示的取值数，与分析台相同。 */
    public static final int MAX_COLUMNS = 50;

    private static final String TOTAL = "合计";

    public PivotTable {
        headers = List.copyOf(headers);
        metrics = List.copyOf(metrics);
        lines = List.copyOf(lines);
    }

    /**
     * 一行。
     *
     * @param total 是否为小计或合计
     */
    public record Line(String label, boolean total, List<@Nullable Object> values) {
        public Line {
            values = Collections.unmodifiableList(new ArrayList<>(values));
        }
    }

    /** 把长表结果排成交叉表。 */
    public static PivotTable of(QueryResult result, PivotData pivot) {
        Builder b = new Builder(result, pivot);
        return b.build(pivot.flipped());
    }

    /** 以表头为键的行，供 CSV 下载；表头重复时加序号，避免互相覆盖。 */
    List<Map<String, Object>> records() {
        List<String> names = new ArrayList<>();
        names.add(corner);
        for (String h : headers) {
            String name = h;
            for (int n = 2; names.contains(name); n++) {
                name = h + " (" + n + ")";
            }
            names.add(name);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Line line : lines) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put(corner, line.label());
            for (int i = 0; i < line.values().size(); i++) {
                row.put(names.get(i + 1), line.values().get(i));
            }
            out.add(row);
        }
        return out;
    }

    private static final class Builder {
        private final List<String> rowKeys;
        private final String column;
        private final List<OutputColumn> columns;
        private final List<OutputColumn> metrics;
        private final List<@Nullable Object> values;
        private final boolean cut;
        private final boolean totals;
        private final Map<List<String>, Map<List<Object>, Map<String, Object>>> groups =
                new HashMap<>();

        /** 每个行分组的单元格，按结果中的先后顺序。 */
        private final Map<List<Object>, Map<Object, Map<String, Object>>> cells =
                new LinkedHashMap<>();

        private final List<Line> lines = new ArrayList<>();

        Builder(QueryResult result, PivotData pivot) {
            rowKeys = pivot.rows();
            column = pivot.column();
            columns = result.columns();
            metrics =
                    columns.stream()
                            .filter(c -> "metric".equals(c.role()) || "derived".equals(c.role()))
                            .toList();
            var distinct = new LinkedHashSet<@Nullable Object>();
            for (Map<String, Object> row : result.rows()) {
                distinct.add(row.get(column));
                cells.computeIfAbsent(tuple(row, rowKeys), k -> new HashMap<>())
                        .put(row.get(column), row);
            }
            cut = distinct.size() > MAX_COLUMNS;
            values = distinct.stream().limit(MAX_COLUMNS).toList();
            totals = !pivot.summaries().isEmpty();
            for (PivotSummary s : pivot.summaries()) {
                Map<List<Object>, Map<String, Object>> rows = new HashMap<>();
                s.rows().forEach(r -> rows.put(tuple(r, s.keys()), r));
                groups.put(s.keys(), rows);
            }
        }

        PivotTable build(boolean flipped) {
            visit(List.copyOf(cells.keySet()), 0);
            if (totals && !rowKeys.isEmpty() && !cells.isEmpty()) {
                lines.add(new Line(TOTAL, true, summary(List.of())));
            }
            List<String> heads =
                    new ArrayList<>(
                            values.stream().map(v -> v == null ? "（空）" : v.toString()).toList());
            if (totals) {
                heads.add(TOTAL);
            }
            if (!flipped) {
                String corner =
                        rowKeys.stream().map(this::label).collect(Collectors.joining(" / "));
                return table(corner, heads, lines);
            }
            int width = metrics.size();
            List<Line> turned = new ArrayList<>();
            for (int i = 0; i < heads.size(); i++) {
                List<@Nullable Object> line = new ArrayList<>();
                for (Line row : lines) {
                    line.addAll(row.values().subList(i * width, (i + 1) * width));
                }
                turned.add(new Line(heads.get(i), totals && i == heads.size() - 1, line));
            }
            return table(label(column), lines.stream().map(Line::label).toList(), turned);
        }

        private PivotTable table(String corner, List<String> heads, List<Line> body) {
            List<String> headers = new ArrayList<>();
            List<OutputColumn> shown = new ArrayList<>();
            for (String head : heads) {
                for (OutputColumn m : metrics) {
                    headers.add(head + " · " + m.label());
                    shown.add(m);
                }
            }
            return new PivotTable(corner.isEmpty() ? "指标" : corner, headers, shown, body, cut);
        }

        /** 按层级展开行，每个上级分组之后加一行小计。 */
        private void visit(List<List<Object>> keys, int level) {
            if (!totals || level >= rowKeys.size()) {
                keys.forEach(this::detail);
                return;
            }
            Map<@Nullable Object, List<List<Object>>> parts = new LinkedHashMap<>();
            keys.forEach(k -> parts.computeIfAbsent(k.get(level), v -> new ArrayList<>()).add(k));
            for (List<List<Object>> part : parts.values()) {
                visit(part, level + 1);
                if (level + 1 < rowKeys.size()) {
                    List<Object> key = part.getFirst().subList(0, level + 1);
                    lines.add(new Line(text(key) + " 小计", true, summary(key)));
                }
            }
        }

        private void detail(List<Object> key) {
            Map<Object, Map<String, Object>> row = cells.getOrDefault(key, Map.of());
            List<@Nullable Object> line = new ArrayList<>();
            values.forEach(v -> add(line, row.get(v)));
            if (totals) {
                add(line, total(rowKeys, key));
            }
            String label = text(key);
            lines.add(new Line(label.isEmpty() ? "全部" : label, false, line));
        }

        /** 一个上级分组在各列和合计列的重算结果。 */
        private List<@Nullable Object> summary(List<Object> key) {
            List<String> by = rowKeys.subList(0, key.size());
            List<String> across = new ArrayList<>(by);
            across.add(column);
            List<@Nullable Object> line = new ArrayList<>();
            for (Object v : values) {
                List<Object> at = new ArrayList<>(key);
                at.add(v);
                add(line, total(across, at));
            }
            add(line, total(by, key));
            return line;
        }

        private @Nullable Map<String, Object> total(List<String> by, List<Object> key) {
            return groups.getOrDefault(by, Map.of()).get(key);
        }

        private void add(List<@Nullable Object> line, @Nullable Map<String, Object> row) {
            metrics.forEach(m -> line.add(row == null ? null : row.get(m.name())));
        }

        private String label(String key) {
            return columns.stream()
                    .filter(c -> c.name().equals(key))
                    .map(OutputColumn::label)
                    .findFirst()
                    .orElse(key);
        }

        private static String text(List<Object> key) {
            return key.stream()
                    .map(v -> v == null ? "—" : v.toString())
                    .collect(Collectors.joining(" / "));
        }

        private static List<Object> tuple(Map<String, Object> row, List<String> keys) {
            return keys.stream().map(row::get).toList();
        }
    }
}
