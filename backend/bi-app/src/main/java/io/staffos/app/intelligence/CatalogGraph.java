package io.staffos.app.intelligence;

import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 按当前语义快照和权限建立投影。图中不包含物理列、业务行或用户属性。 */
public final class CatalogGraph {
    public record Node(String id, String type, String key, String name) {}

    public record Edge(String source, String target, String relation) {}

    record Document(
            String key, String name, List<String> aliases, String description, String context) {
        String text() {
            return name
                    + " "
                    + key
                    + " "
                    + String.join(" ", aliases)
                    + " "
                    + description
                    + " "
                    + context;
        }
    }

    private final Map<String, Node> nodes = new LinkedHashMap<>();
    private final List<Edge> edges = new ArrayList<>();
    private final List<Document> docs = new ArrayList<>();
    private final String namespace;

    CatalogGraph(SemanticModel model, Scope scope) {
        List<Metric> visible =
                model.metrics().stream()
                        .filter(m -> SemanticSearch.queryable(model, m, scope))
                        .toList();
        for (Metric m : visible) {
            add("metric", m.key(), m.name());
        }
        for (Metric m : visible) {
            String id = "metric:" + m.key();
            for (String child : m.dependsOn()) {
                link(id, "metric:" + child, "依赖");
            }
            var sources = model.datasetsOf(m.key());
            for (String key : sources) {
                model.dataset(key).ifPresent(ds -> link(id, add("dataset", key, ds.name()), "取自"));
            }
            for (var dim : model.dimensions()) {
                if (!sources.isEmpty()
                        && SemanticSearch.visible(model, dim.domain(), scope)
                        && sources.stream()
                                .allMatch(k ->
                                        model.dataset(k)
                                                .flatMap(ds -> ds.fieldForDimension(dim.key()))
                                                .filter(f -> f.sensitivity() <= scope.clearance())
                                                .isPresent())) {
                    link(id, add("dimension", dim.key(), dim.name()), "可分组");
                }
            }
        }
        for (var dim : model.dimensions()) {
            if (dim.parent() != null) {
                link("dimension:" + dim.key(), "dimension:" + dim.parent(), "上级维度");
            }
        }
        Map<String, List<String>> context = new LinkedHashMap<>();
        for (Edge edge : edges) {
            context.computeIfAbsent(edge.source(), k -> new ArrayList<>())
                    .add(nodes.get(edge.target()).name());
        }
        for (Metric m : visible) {
            docs.add(
                    new Document(
                            m.key(),
                            m.name(),
                            m.synonyms(),
                            java.util.Objects.toString(m.description(), ""),
                            String.join(
                                    " ", context.getOrDefault("metric:" + m.key(), List.of()))));
        }
        namespace =
                Hashing.sha256(
                        scope.tenant()
                                + "|"
                                + model.version()
                                + "|"
                                + nodes
                                + "|"
                                + edges
                                + "|"
                                + docs);
    }

    private String add(String type, String key, String name) {
        String id = type + ":" + key;
        nodes.putIfAbsent(id, new Node(id, type, key, name));
        return id;
    }

    private void link(String source, String target, String relation) {
        if (nodes.containsKey(source) && nodes.containsKey(target)) {
            edges.add(new Edge(source, target, relation));
        }
    }

    String namespace() {
        return namespace;
    }

    Map<String, Node> nodes() {
        return nodes;
    }

    List<Edge> edges() {
        return edges;
    }

    List<Document> documents() {
        return docs;
    }

    /** 每个可见指标直接支持其中哪些维度或数据集。按目录顺序返回，一个都不支持的指标对应空集合。 */
    Map<String, Set<String>> supports(Set<String> targets) {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        for (Document doc : docs) {
            out.put(doc.key(), new java.util.LinkedHashSet<>());
        }
        for (Edge edge : edges) {
            if (edge.source().startsWith("metric:") && targets.contains(edge.target())) {
                out.get(nodes.get(edge.source()).key()).add(edge.target());
            }
        }
        return out;
    }

    List<Edge> neighborhood(String root, int depth) {
        var frontier = new java.util.LinkedHashSet<>(Set.of(root));
        var result = new java.util.LinkedHashSet<Edge>();
        for (int i = 0; i < depth; i++) {
            var next = new java.util.LinkedHashSet<String>();
            for (Edge edge : edges) {
                if (frontier.contains(edge.source()) || frontier.contains(edge.target())) {
                    result.add(edge);
                    next.add(edge.source());
                    next.add(edge.target());
                }
            }
            frontier = next;
        }
        return new ArrayList<>(result);
    }
}
