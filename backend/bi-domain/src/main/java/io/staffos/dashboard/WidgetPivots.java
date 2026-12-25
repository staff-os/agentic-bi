package io.staffos.dashboard;

import io.staffos.analysis.AnalysisCalculations;
import io.staffos.analysis.AnalysisCalculations.PivotSummary;
import io.staffos.analysis.AnalysisLayout;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.dashboard.DashboardService.PivotData;
import io.staffos.dashboard.DashboardService.WidgetData;
import io.staffos.dashboard.DashboardSpec.Pivot;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** 看板的交叉表组件。小计和合计每次按查看人的权限、当前筛选和下钻重新编译，不从单元格相加。 */
final class WidgetPivots {
    /** 最多 3 个行维度和 1 个列维度，与分析台相同。 */
    static final int MAX_DIMENSIONS = AnalysisLayout.MAX_ROWS + 1;

    private WidgetPivots() {}

    static void validate(Widget w, String field) {
        Pivot p = w.pivot();
        boolean crosstab = DashboardSpec.PIVOT.equals(w.kind());
        if (p == null) {
            if (crosstab) {
                throw DashboardRules.invalid(field, "交叉表需要选择列维度");
            }
            return;
        }
        if (!crosstab) {
            throw DashboardRules.invalid(field, "只有交叉表组件可以设置列维度");
        }
        SemanticQuery q = w.query();
        if (q == null) {
            return;
        }
        // 小计按维度标识重新编译，改了名称或层级的引用对应不上。
        if (q.dimensions().stream().anyMatch(d -> d.alias() != null || d.level() != null)) {
            throw DashboardRules.invalid(field, "交叉表的维度不能使用别名或层级");
        }
        if (q.dimensions().stream().filter(d -> d.dimension().equals(p.column())).count() != 1) {
            throw DashboardRules.invalid(field, "交叉表的列维度必须是组件已选的维度");
        }
        if (p.total() && q.having() != null) {
            throw DashboardRules.invalid(field, "按指标条件筛选后无法重新计算交叉表小计，请取消合计或移除指标条件");
        }
    }

    static WidgetData data(
            QueryService queries,
            Scope s,
            Widget w,
            WidgetQueries.Composed c,
            SemanticModel model) {
        SemanticQuery q = c.query();
        // 下钻会换掉维度，因此按实际执行的查询判断脱敏。
        Set<String> masked = queries.compile(q, model, s).masks().keySet();
        var usable = WidgetCalculations.usable(w, q, masked, model);
        var calculations = new AnalysisCalculations(queries, s, q, usable.calculations());
        QueryResult result = calculations.result();
        List<String> notices = new ArrayList<>(usable.notices());
        PivotData pivot = layout(w, c, masked, model, calculations, notices);
        if (pivot != null && !result.rows().isEmpty()) {
            // 下载的 CSV 与页面使用同样的行列。
            queries.replaceRows(result, PivotTable.of(result, pivot).records(), s);
        }
        return new WidgetData(
                result,
                c.applied(),
                c.ignored(),
                c.timeFollowed(),
                c.drill(),
                notices,
                pivot,
                null);
    }

    private static @Nullable PivotData layout(
            Widget w,
            WidgetQueries.Composed c,
            Set<String> masked,
            SemanticModel model,
            AnalysisCalculations calculations,
            List<String> notices) {
        Pivot p = java.util.Objects.requireNonNull(w.pivot());
        SemanticQuery q = c.query();
        List<String> dimensions = q.dimensions().stream().map(d -> d.dimension()).toList();
        List<String> hidden = dimensions.stream().filter(masked::contains).toList();
        if (!hidden.isEmpty()) {
            // 脱敏后的取值会把不同分组写进同一个单元格，后一个会覆盖前一个。
            String names =
                    hidden.stream()
                            .map(k -> "「" + model.dimension(k).map(d -> d.name()).orElse(k) + "」")
                            .collect(Collectors.joining("、"));
            notices.add(names + "对你脱敏，不能排成交叉表，以下为明细表格");
            return null;
        }
        String column = column(p.column(), c.drill(), model);
        List<String> rows =
                new ArrayList<>(dimensions.stream().filter(d -> !d.equals(column)).toList());
        TimeSpec time = q.time();
        if (time != null && time.grain() != null) {
            rows.add(AnalysisLayout.PERIOD);
        }
        List<PivotSummary> summaries = List.of();
        if (p.total()) {
            try {
                summaries = calculations.pivot(rows, column);
            } catch (BiException e) {
                if (e.code() != ErrorCode.INVALID_REQUEST) {
                    throw e;
                }
                notices.add("未显示小计和合计：" + e.getMessage());
            }
        }
        return new PivotData(column, rows, p.flipped(), summaries);
    }

    /** 从列维度下钻后，列换成更细的维度。 */
    private static String column(
            String column, DrillStep.@Nullable Drill drill, SemanticModel model) {
        if (drill == null) {
            return column;
        }
        String key = WidgetQueries.dimensionKey(model, column).orElse(column);
        return drill.path().getFirst().dimension().equals(key) ? drill.at() : column;
    }
}
