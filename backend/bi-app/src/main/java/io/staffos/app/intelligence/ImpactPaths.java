package io.staffos.app.intelligence;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.graph.AssetDependencySource.Asset;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.semantic.graph.DependencyEdge;
import io.staffos.semantic.graph.GraphRef;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 每个节点按本次请求的权限核对。路径中途不可见时，不再向上游资产传播。 */
final class ImpactPaths {
  private final ImpactGraph graph;
  private final Scope scope;
  private final PermissionEngine permissions;
  private final Map<GraphRef, Boolean> allowed = new HashMap<>();
  private final Map<GraphRef, Set<String>> paths = new LinkedHashMap<>();
  private final Map<GraphRef, Set<String>> widgets = new HashMap<>();
  private boolean incomplete;
  private int visited;

  ImpactPaths(ImpactGraph graph, Scope scope, PermissionEngine permissions) {
    this.graph = graph;
    this.scope = scope;
    this.permissions = permissions;
  }

  boolean visible(GraphRef ref) {
    if (!graph.labels.containsKey(ref)) {
      return false;
    }
    if (allowed.containsKey(ref)) {
      return allowed.get(ref);
    }
    allowed.put(ref, false);
    boolean ok = permitted(ref);
    allowed.put(ref, ok);
    return ok;
  }

  private boolean permitted(GraphRef ref) {
    var model = graph.model;
    Asset asset = graph.assets.get(ref);
    if (asset != null && !accessible(asset)) {
      return false;
    }
    if (ref.type().equals("widget")) {
      var parent = graph.assets.get(graph.parents.get(ref));
      if (!accessible(parent)) {
        return false;
      }
    }
    switch (ref.type()) {
      case "dataset" -> {
        var ds = model.dataset(ref.key()).orElseThrow();
        if (!SemanticSearch.visible(model, ds.domain(), scope)) {
          return false;
        }
      }
      case "field" -> {
        int dot = ref.key().indexOf('.');
        var ds = model.dataset(ref.key().substring(0, dot)).orElseThrow();
        try {
          permissions.requireField(ds, ds.field(ref.key().substring(dot + 1)).orElseThrow(), scope);
        } catch (BiException ex) {
          return false;
        }
      }
      case "dimension" -> {
        if (!SemanticSearch.visible(
            model, model.dimension(ref.key()).orElseThrow().domain(), scope)) {
          return false;
        }
      }
      case "metric", "caliber" -> {
        String key =
            ref.type().equals("metric")
                ? ref.key()
                : model.caliber(ref.key()).orElseThrow().metric();
        if (!SemanticSearch.queryable(model, model.metric(key).orElseThrow(), scope)) {
          return false;
        }
      }
      default -> {}
    }
    if (ref.type().equals("dashboard") || ref.type().equals("draft")) {
      return true;
    }
    return graph.requirements.getOrDefault(ref, Set.of()).stream().allMatch(this::visible);
  }

  private boolean accessible(Asset asset) {
    return asset.shared() || scope.isAdmin() || asset.owner().equals(scope.userId());
  }

  void collect(Set<GraphRef> roots, Map<GraphRef, List<DependencyEdge>> edges) {
    for (var ref : graph.unresolved) {
      if (visible(ref)) {
        incomplete = true;
      }
    }
    for (var root : roots.stream().sorted().toList()) {
      if (visible(root)) {
        walk(root, edges, new ArrayList<>(), graph.labels.get(root), "");
      }
    }
  }

  private void walk(
      GraphRef node,
      Map<GraphRef, List<DependencyEdge>> edges,
      List<GraphRef> path,
      String text,
      String widget) {
    if (path.size() > 12 || ++visited > 30000 || path.contains(node)) {
      incomplete = true;
      return;
    }
    if (node.type().equals("widget")) {
      widget = graph.widgetKeys.get(node);
    }
    Asset asset = graph.assets.get(node);
    if (asset != null) {
      if (asset.board() != null
          && !asset.selected().isEmpty()
          && !asset.selected().contains(widget)) {
        return;
      }
      if (graph.unresolved.contains(node)) {
        return;
      }
      widgets.computeIfAbsent(node, k -> new HashSet<>()).add(widget);
    }
    if (node.type().equals("metric") || asset != null) {
      var reasons = paths.computeIfAbsent(node, k -> new LinkedHashSet<>());
      if (reasons.size() < 50) {
        reasons.add(text);
      } else {
        incomplete = true;
      }
    }
    path.add(node);
    for (var e : edges.getOrDefault(node, List.of())) {
      var next = e.source();
      if (!visible(next)) {
        continue;
      }
      if (next.type().equals("widget") && graph.unresolved.contains(next)) {
        continue;
      }
      if (visited >= 30000) {
        incomplete = true;
        break;
      }
      walk(next, edges, path, text + " → " + role(e.role()) + graph.labels.get(next), widget);
    }
    path.removeLast();
  }

  private static String role(String role) {
    return switch (role) {
      case "FILTER" -> "过滤条件 · ";
      case "TIME" -> "时间字段 · ";
      case "NUMERATOR" -> "分子 · ";
      case "DENOMINATOR" -> "分母 · ";
      case "MEASURE" -> "聚合 · ";
      case "DERIVED_FROM" -> "计算字段 · ";
      case "PINS_CALIBER" -> "固定版本 · ";
      case "USES_DIMENSION" -> "维度 · ";
      default -> "";
    };
  }

  boolean incomplete() {
    return incomplete;
  }

  Map<GraphRef, Set<String>> paths() {
    return paths;
  }

  Set<String> widgets(GraphRef asset) {
    return widgets.getOrDefault(asset, Set.of());
  }
}
