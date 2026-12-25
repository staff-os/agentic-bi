package io.staffos.app.intelligence;

import io.staffos.app.intelligence.ImpactService.ImpactNetwork;
import io.staffos.app.intelligence.ImpactService.ImpactNode;
import io.staffos.app.store.SharedSemantics;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.semantic.graph.GraphRef;
import io.staffos.semantic.model.Dataset;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/** 从本租户的实时投影读取资产定义。物理表列只在本次请求中补充，不发送到图服务。 */
@Service
public class LineageService {
    private final SharedSemantics semantics;
    private final GraphProjector projector;
    private final PermissionEngine permissions;

    public LineageService(
            SharedSemantics semantics, GraphProjector projector, PermissionEngine permissions) {
        this.semantics = semantics;
        this.projector = projector;
        this.permissions = permissions;
    }

    public record LineageTarget(
            @NotBlank @Size(max = 32) String kind,
            @NotBlank @Size(max = 512) String key,
            @Size(max = 512) String table,
            @Size(max = 512) String column,
            @Size(max = 512) String widget,
            Long version) {}

    public record LineageEntry(String kind, String key, String name) {}

    public record LineageResult(boolean complete, ImpactNetwork graph) {}

    public List<LineageEntry> catalog(Scope scope) {
        var g = projector.project(scope.tenant(), semantics.view());
        var paths = new ImpactPaths(g, scope, permissions);
        var entries = new LinkedHashSet<LineageEntry>();
        for (var ref : g.labels.keySet()) {
            if (!(g.assets.containsKey(ref)
                            || Set.of("dataset", "metric", "field").contains(ref.type()))
                    || !paths.visible(ref)) {
                continue;
            }
            entries.add(new LineageEntry(ref.type(), ref.key(), g.labels.get(ref)));
            if (ref.type().equals("dataset")) {
                var source = g.model.dataset(ref.key()).orElseThrow().dataSource();
                entries.add(new LineageEntry("source", source, source));
            }
        }
        return entries.stream()
                .sorted(
                        Comparator.comparing(LineageEntry::kind)
                                .thenComparing(LineageEntry::name)
                                .thenComparing(LineageEntry::key))
                .toList();
    }

    public LineageResult trace(Scope scope, LineageTarget target) {
        var g = projector.project(scope.tenant(), semantics.view());
        return trace(g, new ImpactPaths(g, scope, permissions), target);
    }

    static LineageResult trace(ImpactGraph g, ImpactPaths paths, LineageTarget target) {
        if (target.kind().equals("source") || target.kind().equals("all")) {
            return physical(g, paths, target);
        }
        var root = new GraphRef(target.kind(), target.key());
        var asset = g.assets.get(root);
        if ((asset == null && !Set.of("field", "metric", "dataset").contains(root.type()))
                || !paths.visible(root)) {
            throw missing();
        }
        if (target.version() != null
                && asset != null
                && !asset.revision().equals(target.version().toString())) {
            throw new BiException(ErrorCode.CONFLICT, "资产版本已变化，请刷新页面");
        }
        if (Set.of("dashboard", "draft", "subscription").contains(root.type())) {
            return board(g, paths, root, target.widget());
        }
        paths.collect(Set.of(root), g.incoming, true);
        return new LineageResult(!paths.incomplete(), paths.network());
    }

    // 以图表为起点，保留订阅选中的图表，避免从看板反查时混入同一看板的其他订阅。
    private static LineageResult board(
            ImpactGraph g, ImpactPaths paths, GraphRef root, String widget) {
        var asset = g.assets.get(root);
        boolean subscription = root.type().equals("subscription");
        var board = subscription ? new GraphRef("dashboard", asset.board()) : root;
        if (!paths.visible(board)) {
            throw missing();
        }
        Set<GraphRef> roots = new LinkedHashSet<>();
        for (var ref : g.requirements.getOrDefault(board, Set.of())) {
            var key = g.widgetKeys.get(ref);
            if (key == null || widget != null && !widget.equals(key)) {
                continue;
            }
            if (subscription && !asset.selected().isEmpty() && !asset.selected().contains(key)) {
                continue;
            }
            if (paths.visible(ref) && !g.unresolved.contains(ref)) {
                roots.add(ref);
            }
        }
        if (widget != null && roots.isEmpty()) {
            throw missing();
        }
        paths.collect(roots, g.incoming, true);
        var graph = paths.network();
        if (subscription) {
            graph = endingAt(graph, Set.of(root.id()));
        }
        return new LineageResult(!paths.incomplete(), graph);
    }

    static ImpactNetwork endingAt(ImpactNetwork graph, Set<String> ids) {
        var routes = graph.routes().stream().filter(r -> ids.contains(r.getLast())).toList();
        var used = new LinkedHashSet<String>();
        routes.forEach(used::addAll);
        return new ImpactNetwork(
                graph.nodes().stream().filter(n -> used.contains(n.id())).toList(), routes);
    }

    private record Binding(String table, String column) {}

    private static LineageResult physical(ImpactGraph g, ImpactPaths paths, LineageTarget target) {
        Set<GraphRef> roots = new LinkedHashSet<>();
        Map<String, List<Binding>> fields = new HashMap<>();
        Map<String, String> sources = new HashMap<>();
        for (var ds : g.model.datasets()) {
            var ref = new GraphRef("dataset", ds.key());
            if (!target.kind().equals("all") && !ds.dataSource().equals(target.key())) {
                continue;
            }
            if (!paths.visible(ref)) {
                continue;
            }
            roots.add(ref);
            sources.put(ref.id(), ds.dataSource());
            for (var f : ds.fields()) {
                fields.put(GraphRef.field(ds.key(), f.key()).id(), bindings(ds, f));
            }
        }
        paths.collect(roots, g.incoming, true);
        var network = paths.network();
        var nodes = new LinkedHashMap<String, ImpactNode>();
        var lookup = new HashMap<String, ImpactNode>();
        network.nodes().forEach(n -> lookup.put(n.id(), n));
        var routes = new ArrayList<List<String>>();
        for (var path : network.routes()) {
            List<Binding> bound =
                    path.size() > 1 ? fields.getOrDefault(path.get(1), List.of()) : List.of();
            var source = sources.get(path.getFirst());
            if (bound.isEmpty() && matches(target, null)) {
                routes.add(route(nodes, lookup, source, null, path));
            }
            // 底表按日期分段时，字段来自每一张底表。
            for (var binding : bound) {
                if (matches(target, binding)) {
                    routes.add(route(nodes, lookup, source, binding, path));
                }
            }
        }
        return new LineageResult(
                !paths.incomplete(), new ImpactNetwork(List.copyOf(nodes.values()), routes));
    }

    private static List<String> route(
            Map<String, ImpactNode> nodes,
            Map<String, ImpactNode> lookup,
            String source,
            @Nullable Binding binding,
            List<String> path) {
        var route = new ArrayList<String>();
        route.add(add(nodes, "source", source, source));
        if (binding != null) {
            String table = source + "\n" + binding.table();
            route.add(add(nodes, "table", table, binding.table()));
            route.add(add(nodes, "column", table + "\n" + binding.column(), binding.column()));
        }
        for (var id : path) {
            nodes.putIfAbsent(id, lookup.get(id));
        }
        route.addAll(path);
        return route;
    }

    private static boolean matches(LineageTarget target, @Nullable Binding b) {
        if (target.table() == null) {
            return target.column() == null;
        }
        return b != null
                && b.table().equalsIgnoreCase(target.table())
                && (target.column() == null || b.column().equalsIgnoreCase(target.column()));
    }

    private static List<Binding> bindings(Dataset ds, Dataset.DatasetField field) {
        if (ds.customSql() || field.calculated() || !field.inputs().isEmpty()) {
            return List.of();
        }
        String alias = field.alias();
        List<String> tables =
                ds.baseAlias().equals(alias)
                        ? ds.baseTables()
                        : ds.joins().stream()
                                .filter(j -> j.alias().equals(alias))
                                .map(Dataset.Join::table)
                                .limit(1)
                                .toList();
        String column = field.expr().substring(field.expr().indexOf('.') + 1);
        return tables.stream().filter(t -> !t.isBlank()).map(t -> new Binding(t, column)).toList();
    }

    private static String add(Map<String, ImpactNode> nodes, String kind, String key, String name) {
        String id = new GraphRef(kind, key).id();
        nodes.putIfAbsent(id, new ImpactNode(id, kind, name));
        return id;
    }

    private static BiException missing() {
        return new BiException(ErrorCode.NOT_FOUND, "资产不存在或当前不可见");
    }
}
