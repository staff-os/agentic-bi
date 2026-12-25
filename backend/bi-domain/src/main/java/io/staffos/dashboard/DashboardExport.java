package io.staffos.dashboard;

import io.staffos.dashboard.DashboardService.WidgetData;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.result.DataFreshness;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** Lays a dashboard's widget data out as a workbook: a summary sheet, then one sheet per widget. */
final class DashboardExport {
    /** The most rows a widget's sheet holds. */
    static final int MAX_ROWS = 10_000;

    static final String SUMMARY = "说明";
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmm");

    private DashboardExport() {}

    /**
     * One widget's outcome.
     *
     * @param widget the widget
     * @param data its data, or null when it failed
     * @param error why it failed, or null
     */
    record Part(Widget widget, @Nullable WidgetData data, @Nullable String error) {}

    /** The workbook's sheets. */
    static List<XlsxWriter.Sheet> sheets(
            DashboardSpec spec,
            FilterState state,
            List<Part> parts,
            SemanticModel model,
            String by,
            ZonedDateTime at) {
        List<String> wanted = new ArrayList<>();
        wanted.add(SUMMARY);
        parts.forEach(p -> wanted.add(title(p.widget())));
        List<String> names = XlsxWriter.names(wanted);

        List<XlsxWriter.Sheet> out = new ArrayList<>();
        out.add(
                new XlsxWriter.Sheet(
                        names.get(0), summary(spec, state, parts, names, model, by, at)));
        for (int i = 0; i < parts.size(); i++) {
            out.add(new XlsxWriter.Sheet(names.get(i + 1), widgetRows(parts.get(i), model)));
        }
        return out;
    }

    /** {@code 交易经营日报_20261215_0932.xlsx}, without characters file systems refuse. */
    static String fileName(DashboardSpec spec, ZonedDateTime at) {
        String title = spec.title().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").strip();
        return (title.isEmpty() ? "看板" : title) + "_" + at.format(FILE_TIME) + ".xlsx";
    }

    private static List<List<@Nullable Object>> summary(
            DashboardSpec spec,
            FilterState state,
            List<Part> parts,
            List<String> names,
            SemanticModel model,
            String by,
            ZonedDateTime at) {
        List<List<@Nullable Object>> rows = new ArrayList<>();
        rows.add(row("看板", spec.title()));
        rows.add(row("导出人", by));
        rows.add(row("导出时间", at.format(MINUTE)));
        rows.add(row("时间范围", timeText(spec, state)));
        rows.add(row("筛选", valuesText(filterValues(spec, state), model)));
        if (!state.linkage().isEmpty()) {
            rows.add(row("联动", valuesText(state.linkage(), model)));
        }
        rows.add(List.of());
        rows.add(row("组件", "工作表", "口径", "数据截至", "说明"));
        List<String> late = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            Part p = parts.get(i);
            WidgetData d = p.data();
            String calibers = "";
            String through = "";
            String note = p.error() == null ? "" : "无法导出：" + p.error();
            if (d != null) {
                calibers =
                        d.result().columns().stream()
                                .map(OutputColumn::caliber)
                                .filter(Objects::nonNull)
                                .distinct()
                                .collect(Collectors.joining("、"));
                through = through(d.result().freshness());
                d.result().freshness().stream()
                        .filter(DataFreshness::late)
                        .map(f -> f.note() == null ? f.name() + "数据延迟" : f.note())
                        .forEach(late::add);
                note = notes(d, model);
            }
            rows.add(row(title(p.widget()), names.get(i + 1), calibers, through, note));
        }
        rows.add(List.of());
        rows.add(row("数据按导出人的权限计算，脱敏字段保持脱敏。"));
        Set<String> distinct = new LinkedHashSet<>(late);
        if (!distinct.isEmpty()) {
            rows.add(row("注意：部分数据未按时更新：" + String.join("；", distinct)));
        }
        return rows;
    }

    private static List<List<@Nullable Object>> widgetRows(Part p, SemanticModel model) {
        List<List<@Nullable Object>> rows = new ArrayList<>();
        WidgetData d = p.data();
        if (d == null) {
            rows.add(row("无法导出：" + p.error()));
            return rows;
        }
        DrillStep.Drill drill = d.drill();
        if (drill != null) {
            rows.add(row(drillText(drill, model)));
        }
        d.notices().forEach(n -> rows.add(row(n)));
        QueryResult r = d.result();
        boolean cut = r.rows().size() > MAX_ROWS;
        DashboardService.PivotData pivot = d.pivot();
        if (cut || r.truncated()) {
            rows.add(
                    row(
                            "数据已截断，只包含前 "
                                    + Math.min(r.rows().size(), MAX_ROWS)
                                    + (pivot == null ? " 行" : " 个分组")
                                    + (pivot == null || pivot.summaries().isEmpty()
                                            ? ""
                                            : "，小计和合计仍按全部数据计算")));
        }
        if (pivot != null) {
            crosstab(rows, PivotTable.of(r, pivot));
            return rows;
        }
        List<OutputColumn> columns = r.columns();
        List<@Nullable Object> header = new ArrayList<>();
        columns.forEach(c -> header.add(c.label()));
        rows.add(header);
        r.rows().stream()
                .limit(MAX_ROWS)
                .forEach(values -> {
                    List<@Nullable Object> line = new ArrayList<>();
                    columns.forEach(c -> line.add(values.get(c.name())));
                    rows.add(line);
                });
        Map<String, Object> total = r.total();
        if (total != null) {
            List<@Nullable Object> line = new ArrayList<>();
            columns.forEach(c -> line.add(total.get(c.name())));
            if (!line.isEmpty() && line.get(0) == null) {
                line.set(0, "合计");
            }
            rows.add(line);
        }
        return rows;
    }

    /** 与页面相同的行列，小计和合计为重算结果。 */
    private static void crosstab(List<List<@Nullable Object>> rows, PivotTable t) {
        if (t.cut()) {
            rows.add(row("列维度只包含前 " + PivotTable.MAX_COLUMNS + " 个取值"));
        }
        List<@Nullable Object> header = new ArrayList<>();
        header.add(t.corner());
        header.addAll(t.headers());
        rows.add(header);
        for (PivotTable.Line line : t.lines()) {
            List<@Nullable Object> out = new ArrayList<>();
            out.add(line.label());
            out.addAll(line.values());
            rows.add(out);
        }
    }

    private static String notes(WidgetData d, SemanticModel model) {
        List<String> out = new ArrayList<>();
        DrillStep.Drill drill = d.drill();
        if (drill != null) {
            out.add(drillText(drill, model));
        }
        if (!d.ignored().isEmpty()) {
            out.add("不适用的筛选：" + names(d.ignored(), model));
        }
        out.addAll(d.notices());
        if (d.result().truncated() || d.result().rows().size() > MAX_ROWS) {
            out.add("已截断");
        }
        return String.join("；", out);
    }

    static String drillText(DrillStep.Drill drill, SemanticModel model) {
        StringBuilder sb = new StringBuilder("下钻：");
        for (DrillStep step : drill.path()) {
            sb.append(name(step.dimension(), model)).append('=').append(step.value()).append(" › ");
        }
        return sb.append(name(drill.at(), model)).toString();
    }

    private static String through(List<DataFreshness> freshness) {
        LocalDate earliest = null;
        for (DataFreshness f : freshness) {
            LocalDate latest = f.latest();
            if (latest != null && (earliest == null || latest.isBefore(earliest))) {
                earliest = latest;
            }
        }
        return earliest == null ? "" : earliest.toString();
    }

    private static String timeText(DashboardSpec spec, FilterState state) {
        TimeRange range = state.time();
        DashboardSpec.TimeFilter filter = spec.filters().time();
        if (range == null && filter != null) {
            range = filter.defaultRange();
        }
        return range == null ? "按各组件自己的时间范围" : DashboardRules.timePhrase(range);
    }

    private static Map<String, List<String>> filterValues(DashboardSpec spec, FilterState state) {
        Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        spec.filters()
                .dimensions()
                .forEach(f -> {
                    List<String> v = state.dimensions().get(f.dimension());
                    out.put(f.dimension(), v == null ? f.defaults() : v);
                });
        return out;
    }

    private static String valuesText(Map<String, List<String>> values, SemanticModel model) {
        String text =
                values.entrySet().stream()
                        .filter(e -> !e.getValue().isEmpty())
                        .map(e -> name(e.getKey(), model) + "=" + String.join("、", e.getValue()))
                        .collect(Collectors.joining("；"));
        return text.isEmpty() ? "无" : text;
    }

    private static String names(List<String> keys, SemanticModel model) {
        return keys.stream().map(k -> name(k, model)).collect(Collectors.joining("、"));
    }

    private static String name(String key, SemanticModel model) {
        return model.dimension(key).map(d -> d.name()).orElse(key);
    }

    private static String title(Widget w) {
        return w.title().isBlank() ? w.id() : w.title();
    }

    private static List<@Nullable Object> row(@Nullable Object... cells) {
        List<@Nullable Object> out = new ArrayList<>();
        for (Object c : cells) {
            out.add(c);
        }
        return out;
    }
}
