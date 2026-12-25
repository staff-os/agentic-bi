package io.staffos.app.intelligence;

import io.staffos.common.Hashing;
import io.staffos.graph.AssetDependencySource.Asset;
import io.staffos.modeling.DatasetSpec;
import io.staffos.semantic.graph.DependencyEdge;
import io.staffos.semantic.graph.GraphRef;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 一次投影只供一个租户使用。名称、查询和所有者留在本地。 */
final class ImpactGraph {
    final SemanticModel model;
    final Map<String, DatasetSpec> specs;
    final Map<GraphRef, Asset> assets = new LinkedHashMap<>();
    final Map<GraphRef, String> labels = new HashMap<>();
    final Map<GraphRef, List<DependencyEdge>> incoming = new HashMap<>();
    final Map<String, DependencyEdge> edges = new LinkedHashMap<>();
    final Map<GraphRef, GraphRef> parents = new HashMap<>();
    final Map<GraphRef, String> widgetKeys = new HashMap<>();
    final Set<GraphRef> unresolved = new HashSet<>();
    final Map<GraphRef, Set<GraphRef>> requirements = new HashMap<>();
    final Set<String> datasets;
    String digest;

    ImpactGraph(SemanticModel model, Map<String, DatasetSpec> specs, Set<String> datasets) {
        this.model = model;
        this.specs = specs;
        this.datasets = datasets;
    }

    GraphRef node(String type, String key, String label) {
        var ref = new GraphRef(type, key);
        labels.put(ref, label);
        return ref;
    }

    void link(GraphRef from, GraphRef to, String role) {
        if (!labels.containsKey(to)) {
            unresolved.add(from);
            return;
        }
        DependencyEdge edge = new DependencyEdge(from, to, role);
        if (edges.putIfAbsent(edge.id(), edge) == null) {
            incoming.computeIfAbsent(to, k -> new ArrayList<>()).add(edge);
            requirements.computeIfAbsent(from, k -> new HashSet<>()).add(to);
        }
    }

    void finish() {
        var versions =
                assets.values().stream()
                        .map(a -> a.ref().id() + "=" + a.revision())
                        .sorted()
                        .toList();
        digest =
                Hashing.sha256(
                        "impact-v1|" + edges.keySet().stream().sorted().toList() + "|" + versions);
    }
}
