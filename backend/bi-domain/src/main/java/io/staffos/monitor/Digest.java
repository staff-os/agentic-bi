package io.staffos.monitor;

import io.staffos.dashboard.DashboardService.WidgetData;
import io.staffos.dashboard.DashboardSpec;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.dashboard.PivotTable;
import io.staffos.monitor.MessageBody.MessageBlock;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.result.QueryResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Turns one widget's data into the blocks of a subscription digest. */
final class Digest {
    /** Rows shown per table or chart. */
    static final int ROWS = 10;

    /** Value columns a crosstab may have before a message shows its plain rows instead. */
    static final int COLUMNS = 8;

    private Digest() {}

    /** The widget as viewers see it: a crosstab keeps its layout as long as it fits a message. */
    static MessageBlock widget(Widget w, WidgetData data) {
        var pivot = data.pivot();
        if (pivot == null || !hasData(data.result())) {
            return widget(w, data.result());
        }
        PivotTable t = PivotTable.of(data.result(), pivot);
        if (t.headers().size() > COLUMNS) {
            return widget(w, data.result());
        }
        List<String> headers = new ArrayList<>();
        headers.add(t.corner());
        headers.addAll(t.headers());
        List<List<String>> cells = new ArrayList<>();
        for (PivotTable.Line line : t.lines().stream().limit(ROWS).toList()) {
            List<String> row = new ArrayList<>();
            row.add(line.label());
            for (int i = 0; i < line.values().size(); i++) {
                row.add(Values.cell(line.values().get(i), t.metrics().get(i)));
            }
            cells.add(row);
        }
        int all = t.lines().size();
        String more = all > ROWS ? "（前 " + ROWS + " 行，共 " + all + " 行）" : "";
        return MessageBlock.table(title(w) + more, headers, cells);
    }

    private static String title(Widget w) {
        return w.title().isBlank() ? "未命名组件" : w.title();
    }

    static MessageBlock widget(Widget w, QueryResult result) {
        String title = title(w);
        List<OutputColumn> cols =
                result.columns().stream().filter(c -> !"compare_base".equals(c.role())).toList();
        if (!hasData(result)) {
            return MessageBlock.note(title, "所选范围内没有数据");
        }
        if (DashboardSpec.KPI.equals(w.kind())) {
            return MessageBlock.kpi(title, kpi(cols, result.rows().get(0)));
        }
        List<Map<String, Object>> rows = result.rows();
        String more = "";
        if (DashboardSpec.LINE.equals(w.kind())) {
            // A trend reads from its latest points.
            if (rows.size() > ROWS) {
                rows = rows.subList(rows.size() - ROWS, rows.size());
                // A truncated trend stops before its latest points, so these are not the most
                // recent ones.
                more =
                        result.truncated()
                                ? "（仅取到前 "
                                        + result.rows().size()
                                        + " 行，可能不含最新数据，以下为其中最后 "
                                        + ROWS
                                        + " 行）"
                                : "（最近 " + ROWS + " 个时间点）";
            }
        } else if (rows.size() > ROWS) {
            rows = rows.subList(0, ROWS);
            String all = (result.truncated() ? "超过 " : "共 ") + result.rows().size() + " 行";
            more = "（前 " + ROWS + " 行，" + all + "）";
        }
        List<List<String>> cells = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            cells.add(cols.stream().map(c -> Values.cell(r.get(c.name()), c)).toList());
        }
        return MessageBlock.table(
                title + more, cols.stream().map(OutputColumn::label).toList(), cells);
    }

    /** {@code ¥460.74万 · 周环比 -9.64%}: the first metric and its comparisons. */
    static String kpi(List<OutputColumn> cols, Map<String, Object> row) {
        List<String> parts = new ArrayList<>();
        OutputColumn metric =
                cols.stream().filter(c -> "metric".equals(c.role())).findFirst().orElse(null);
        if (metric != null) {
            parts.add(Values.cell(row.get(metric.name()), metric));
        }
        for (OutputColumn c : cols) {
            if ("compare".equals(c.role())) {
                parts.add(
                        Condition.compareLabel(c.compare())
                                + " "
                                + Values.cell(row.get(c.name()), c));
            }
        }
        return parts.isEmpty() ? "—" : String.join(" · ", parts);
    }

    /**
     * Whether a result has any metric value. An aggregate over a period without data still returns
     * one row, with nulls.
     */
    static boolean hasData(QueryResult result) {
        List<OutputColumn> metrics =
                result.columns().stream().filter(c -> "metric".equals(c.role())).toList();
        for (Map<String, Object> row : result.rows()) {
            for (OutputColumn m : metrics) {
                if (row.get(m.name()) != null) {
                    return true;
                }
            }
        }
        return false;
    }
}
