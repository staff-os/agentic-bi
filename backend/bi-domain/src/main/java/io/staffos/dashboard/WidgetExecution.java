package io.staffos.dashboard;

import io.staffos.analysis.AnalysisCalculations;
import io.staffos.common.Scope;
import io.staffos.dashboard.DashboardService.WidgetData;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.query.QueryService;
import io.staffos.query.compile.CompiledQuery;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;

/** Reads a widget's rows with the viewer's permissions, the way its kind needs them. */
final class WidgetExecution {
    private WidgetExecution() {}

    static WidgetData run(
            QueryService queries,
            Widget w,
            WidgetQueries.Composed c,
            CompiledQuery base,
            SemanticModel model,
            Scope s) {
        if (w.pivot() != null) {
            return WidgetPivots.data(queries, s, w, c, model);
        }
        if (w.calculations().isEmpty()) {
            // The cached path: dashboards are opened often with the same filters. Every row up to
            // the
            // widget's own limit, not the short preview 问数 shows.
            QueryResult result = queries.page(c.query(), s).result();
            return new WidgetData(
                    result,
                    c.applied(),
                    c.ignored(),
                    c.timeFollowed(),
                    c.drill(),
                    List.of(),
                    null,
                    null);
        }
        // 计算字段每次按查看人的权限取整页重新计算。
        var usable = WidgetCalculations.usable(w, c.query(), base.masks().keySet(), model);
        QueryResult result =
                new AnalysisCalculations(queries, s, c.query(), usable.calculations()).result();
        return new WidgetData(
                result,
                c.applied(),
                c.ignored(),
                c.timeFollowed(),
                c.drill(),
                usable.notices(),
                null,
                null);
    }
}
