package io.staffos.app.intelligence;

import io.staffos.analysis.AnalysisStore;
import io.staffos.app.store.SharedSemantics;
import io.staffos.dashboard.DashboardStore;
import io.staffos.graph.AssetDependencySource;
import io.staffos.graph.AssetDependencySource.Asset;
import io.staffos.graph.AssetDependencySource.Binding;
import io.staffos.modeling.CalcExpression;
import io.staffos.modeling.CalcSql;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.DatasetStore;
import io.staffos.monitor.MonitorStore;
import io.staffos.monitor.StoredDependencies;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.scheduler.ReportScheduler;
import io.staffos.semantic.graph.GraphRef;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.MetricExpression;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 只投影基础目录和当前租户名下已发布的模型。资产按租户各扫描一次。 */
@Component
public class GraphProjector {
    private final DatasetStore datasets;
    private final AssetDependencySource stored;
    private final ReportScheduler scheduler;
    private final QueryService queries;

    public GraphProjector(
            DatasetStore datasets,
            DashboardStore boards,
            AnalysisStore analyses,
            MonitorStore monitors,
            ReportScheduler scheduler,
            QueryService queries) {
        this.datasets = datasets;
        this.stored = new StoredDependencies(boards, analyses, monitors, queries);
        this.scheduler = scheduler;
        this.queries = queries;
    }

    ImpactGraph project(String tenant, SharedSemantics.View view) {
        Map<String, DatasetSpec> specs = new HashMap<>();
        for (var r : datasets.list(tenant)) {
            if (r.published() != null && (tenant.equals(r.tenant()) || "*".equals(r.tenant()))) {
                specs.put(r.key(), r.published());
            }
        }
        Set<String> allowed = new HashSet<>(specs.keySet());
        view.base().datasets().forEach(ds -> allowed.add(ds.key()));
        List<Asset> assets = new ArrayList<>(stored.load(tenant));
        for (var s : scheduler.schedules()) {
            if (!s.owner().tenant().equals(tenant)) {
                continue;
            }
            var metrics =
                    strings(s.variables().get("metrics")).stream()
                            .map(SemanticQuery.MetricRef::of)
                            .toList();
            var dims =
                    strings(s.variables().get("dimensions")).stream()
                            .map(SemanticQuery.DimensionRef::of)
                            .toList();
            var query =
                    new SemanticQuery(
                            "semq/v1", null, metrics, List.of(), dims, null, null, null, List.of(),
                            null, null);
            assets.add(
                    new Asset(
                            new GraphRef("schedule", s.id()),
                            s.name(),
                            s.owner().userId(),
                            false,
                            s.cron() + s.enabled(),
                            List.of(new Binding(query)),
                            null,
                            List.of()));
        }
        Set<String> sharedQuestions = new HashSet<>();
        view.base().verifiedQueries().forEach(v -> sharedQuestions.add(v.id()));
        for (var v : view.model().verifiedQueries(tenant)) {
            // 共享条目须来自部署目录，其余只投影本租户新增的问句。停用后不再算作引用。
            if (v.disabled() || v.tenant() == null && !sharedQuestions.contains(v.id())) {
                continue;
            }
            var query = queries.parser().parse(v.query());
            assets.add(
                    new Asset(
                            new GraphRef("verified", v.id()),
                            v.question(),
                            "",
                            true,
                            v.status().name(),
                            List.of(new Binding(query)),
                            null,
                            List.of()));
        }
        return build(view.model().forTenant(tenant), specs, allowed, assets);
    }

    private static List<String> strings(Object value) {
        return value instanceof List<?> l
                ? l.stream().filter(String.class::isInstance).map(String.class::cast).toList()
                : List.of();
    }

    static ImpactGraph build(
            SemanticModel model,
            Map<String, DatasetSpec> specs,
            Set<String> allowed,
            List<Asset> assets) {
        ImpactGraph g = new ImpactGraph(model, specs, allowed);
        datasets(g);
        metrics(g);
        assets(g, assets);
        g.finish();
        return g;
    }

    private static void datasets(ImpactGraph g) {
        var model = g.model;
        var allowed = g.datasets;
        var specs = g.specs;
        for (var ds : model.datasets()) {
            if (!allowed.contains(ds.key())) {
                continue;
            }
            GraphRef dataset = g.node("dataset", ds.key(), ds.name());
            if (ds.customSql()) {
                g.unresolved.add(dataset);
            }
            for (var f : ds.fields()) {
                GraphRef field = GraphRef.field(ds.key(), f.key());
                g.labels.put(field, f.key());
                g.link(field, dataset, "IN_DATASET");
                if (f.dimension() != null) {
                    model.dimension(f.dimension())
                            .ifPresent(d ->
                                    g.link(
                                            field,
                                            g.node("dimension", d.key(), d.name()),
                                            "MAPS_TO"));
                }
            }
        }
        for (var dim : model.dimensions()) {
            var ref = new GraphRef("dimension", dim.key());
            var parent = new GraphRef("dimension", String.valueOf(dim.parent()));
            if (dim.parent() != null && g.labels.containsKey(ref) && g.labels.containsKey(parent)) {
                g.link(ref, parent, "PARENT");
            }
        }
        for (var spec : specs.values()) {
            for (var f : spec.fields()) {
                if (!f.calculated()) {
                    continue;
                }
                var field = GraphRef.field(spec.key(), f.key());
                if (!g.labels.containsKey(field)) {
                    continue;
                }
                try {
                    for (String key : CalcSql.render(spec, f, "h2").refs()) {
                        g.link(field, GraphRef.field(spec.key(), key), "DERIVED_FROM");
                    }
                } catch (CalcExpression.CalcError ex) {
                    g.unresolved.add(field);
                }
            }
        }
    }

    private static void metrics(ImpactGraph g) {
        var model = g.model;
        var allowed = g.datasets;
        for (var m : model.metrics()) {
            var sources = model.datasetsOf(m.key());
            if (!sources.isEmpty()
                    && allowed.containsAll(sources)
                    && !Boolean.TRUE.equals(m.offline())) {
                g.node("metric", m.key(), m.name());
            }
        }
        for (var c : model.calibers()) {
            if (c.status() != CaliberStatus.ACTIVE
                    || !g.labels.containsKey(new GraphRef("metric", c.metric()))) {
                continue;
            }
            if (!c.isComposite() && !allowed.contains(c.dataset())) {
                continue;
            }
            caliber(g, c);
        }
        for (var m : model.metrics()) {
            var ref = new GraphRef("metric", m.key());
            if (g.labels.containsKey(ref) && m.defaultCaliber() != null) {
                g.link(ref, new GraphRef("caliber", m.defaultCaliber()), "DEFAULT_CALIBER");
            }
        }
    }

    private static void assets(ImpactGraph g, List<Asset> assets) {
        for (var a : assets) {
            g.assets.put(a.ref(), a);
            g.labels.put(a.ref(), a.title());
        }
        for (var a : assets) {
            for (var binding : a.bindings()) {
                var ref = a.ref();
                if (!binding.id().isEmpty()) {
                    var widget =
                            g.node(
                                    "widget",
                                    ref.type()
                                            + "/"
                                            + ref.key()
                                            + "/"
                                            + a.revision()
                                            + "/"
                                            + binding.id(),
                                    binding.label().isBlank()
                                            ? "图表 " + binding.id()
                                            : binding.label());
                    g.parents.put(widget, ref);
                    g.widgetKeys.put(widget, binding.id());
                    g.link(ref, widget, "HAS_WIDGET");
                    ref = widget;
                }
                bind(g, ref, binding);
            }
        }
        for (var a : assets) {
            if (a.board() != null) {
                var board = new GraphRef("dashboard", a.board());
                g.link(a.ref(), board, "SUBSCRIBES_TO");
                var target = g.assets.get(board);
                if (target != null
                        && !target.bindings().stream()
                                .map(Binding::id)
                                .toList()
                                .containsAll(a.selected())) {
                    g.unresolved.add(a.ref());
                }
            }
        }
    }

    private static void caliber(ImpactGraph g, MetricCaliber c) {
        var ref = g.node("caliber", c.id(), c.id());
        if (c.expression() != null) {
            for (String k : MetricExpression.metrics(c.expression())) {
                g.link(ref, new GraphRef("metric", k), "DEPENDS_ON");
            }
            return;
        }
        var aggregation = c.aggregation();
        var numerator = c.numerator();
        var denominator = c.denominator();
        if (aggregation != null) {
            g.link(ref, GraphRef.field(c.dataset(), aggregation.field()), "MEASURE");
        }
        if (numerator != null) {
            g.link(ref, GraphRef.field(c.dataset(), numerator.field()), "NUMERATOR");
        }
        if (denominator != null) {
            g.link(ref, GraphRef.field(c.dataset(), denominator.field()), "DENOMINATOR");
        }
        c.filters().forEach(f -> g.link(ref, GraphRef.field(c.dataset(), f.field()), "FILTER"));
        g.link(ref, GraphRef.field(c.dataset(), c.timeField()), "TIME");
    }

    private static void bind(ImpactGraph g, GraphRef ref, Binding b) {
        var q = b.query();
        Set<String> sources = new HashSet<>();
        if (q.metrics().isEmpty()) {
            g.unresolved.add(ref);
        }
        for (var input : q.metrics()) {
            String key = input.metric();
            if (g.model.metric(key).isEmpty()) {
                List<String> matches =
                        g.model.metrics().stream()
                                .filter(m -> g.labels.containsKey(new GraphRef("metric", m.key())))
                                .filter(m ->
                                        m.name().equals(input.metric())
                                                || m.synonyms().contains(input.metric()))
                                .map(Metric::key)
                                .toList();
                if (matches.size() != 1) {
                    g.unresolved.add(ref);
                    continue;
                }
                key = matches.getFirst();
            }
            String version = input.caliber();
            var owner = g.assets.get(ref);
            if (version == null && owner != null && ref.type().equals("schedule")) {
                // 周报以创建人身份运行，显式口径仍优先于个人偏好。
                String preference = g.model.userMemory(owner.owner()).personalCalibers().get(key);
                if (preference != null
                        && g.model
                                .caliber(preference)
                                .filter(c -> c.status() == CaliberStatus.ACTIVE)
                                .isPresent()) {
                    version = preference;
                }
            }
            if (version == null) {
                g.link(ref, new GraphRef("metric", key), "USES_METRIC");
                sources.addAll(g.model.datasetsOf(key));
            } else {
                var c = g.model.caliber(version).orElse(null);
                if (c == null || !c.metric().equals(key)) {
                    g.unresolved.add(ref);
                    continue;
                }
                g.link(ref, new GraphRef("caliber", c.id()), "PINS_CALIBER");
                if (!c.isComposite()) {
                    sources.add(c.dataset());
                } else {
                    MetricExpression.metrics(c.expression())
                            .forEach(k -> sources.addAll(g.model.datasetsOf(k)));
                }
            }
        }
        dimensions(g, ref, b, sources);
    }

    private static void dimensions(ImpactGraph g, GraphRef ref, Binding b, Set<String> sources) {
        var q = b.query();
        Set<String> dims = new LinkedHashSet<>(b.filters());
        q.dimensions().forEach(d -> dims.add(d.dimension()));
        var filters = q.filters();
        if (filters != null) {
            filters.leaves().forEach(f -> dims.add(f.field()));
        }
        for (String dim : dims) {
            for (String ds : sources) {
                var field = g.model.dataset(ds).flatMap(d -> d.fieldForDimension(dim)).orElse(null);
                if (field != null) {
                    g.link(ref, GraphRef.field(ds, field.key()), "USES_DIMENSION");
                } else if (!b.filters().contains(dim)) {
                    g.unresolved.add(ref);
                }
            }
        }
    }
}
