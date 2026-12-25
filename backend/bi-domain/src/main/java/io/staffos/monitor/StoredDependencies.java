package io.staffos.monitor;

import io.staffos.analysis.AnalysisStore;
import io.staffos.analysis.LayoutQueries;
import io.staffos.dashboard.DashboardRecord;
import io.staffos.dashboard.DashboardSpec;
import io.staffos.dashboard.DashboardStore;
import io.staffos.graph.AssetDependencySource;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import io.staffos.monitor.MonitorSpec.SubscriptionSpec;
import io.staffos.query.QueryService;
import io.staffos.semantic.graph.GraphRef;
import java.util.ArrayList;
import java.util.List;

/** 分别读取草稿、发布版和订阅的图表选择，避免把未发布的引用传递到订阅。 */
public final class StoredDependencies implements AssetDependencySource {
    private final DashboardStore boards;
    private final AnalysisStore analyses;
    private final MonitorStore monitors;
    private final AlertEvaluator alerts;

    public StoredDependencies(
            DashboardStore boards,
            AnalysisStore analyses,
            MonitorStore monitors,
            QueryService queries) {
        this.boards = boards;
        this.analyses = analyses;
        this.monitors = monitors;
        this.alerts = new AlertEvaluator(queries);
    }

    @Override
    public List<Asset> load(String tenant) {
        List<Asset> result = new ArrayList<>();
        for (var r : boards.list(tenant)) {
            if (!tenant.equals(r.tenant())) {
                continue;
            }
            var published = r.published();
            if (published != null) {
                result.add(board(r, published, true));
            }
            if (!r.draft().equals(published)) {
                result.add(board(r, r.draft(), false));
            }
        }
        for (var r : analyses.list(tenant)) {
            if (tenant.equals(r.tenant())) {
                result.add(
                        new Asset(
                                new GraphRef("analysis", r.id()),
                                r.title(),
                                r.owner(),
                                r.shared(),
                                r.updatedAt().toString(),
                                List.of(new Binding(LayoutQueries.toQuery(r.layout()))),
                                null,
                                List.of()));
            }
        }
        for (var r : monitors.list(tenant)) {
            if (!tenant.equals(r.tenant())) {
                continue;
            }
            String rev = Long.toString(r.version());
            if (r.spec() instanceof AlertSpec a) {
                result.add(
                        new Asset(
                                new GraphRef("alert", r.id()),
                                r.name(),
                                r.owner(),
                                false,
                                rev,
                                List.of(new Binding(alerts.query(a))),
                                null,
                                List.of()));
            } else if (r.spec() instanceof SubscriptionSpec s) {
                result.add(
                        new Asset(
                                new GraphRef("subscription", r.id()),
                                r.name(),
                                r.owner(),
                                false,
                                rev,
                                List.of(),
                                s.dashboard(),
                                s.widgets()));
            }
        }
        return List.copyOf(result);
    }

    private static Asset board(DashboardRecord r, DashboardSpec spec, boolean published) {
        var dims =
                spec.filters().dimensions().stream()
                        .map(DashboardSpec.DimensionFilter::dimension)
                        .toList();
        var bindings =
                spec.widgets().stream()
                        .filter(w -> w.query() != null)
                        .map(w -> new Binding(w.id(), w.title(), w.query(), dims))
                        .toList();
        return new Asset(
                new GraphRef(published ? "dashboard" : "draft", r.id()),
                spec.title(),
                r.owner(),
                published && r.visibility() == DashboardRecord.Visibility.TENANT,
                Long.toString(published ? r.publishedVersion() : r.version()),
                bindings,
                null,
                List.of());
    }
}
