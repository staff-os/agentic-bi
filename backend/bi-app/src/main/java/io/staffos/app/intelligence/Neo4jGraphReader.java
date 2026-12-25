package io.staffos.app.intelligence;

import io.staffos.semantic.graph.DependencyEdge;
import io.staffos.semantic.graph.GraphRef;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 远端只保存节点和边的摘要与用途，不传名称、查询或用户属性。 */
record Neo4jGraphReader(GraphIndex index, String ns) implements GraphReader {
    void write(ImpactGraph graph) {
        var rows =
                graph.edges.entrySet().stream()
                        .map(entry -> {
                            var e = entry.getValue();
                            return Map.of(
                                    "id",
                                    entry.getKey(),
                                    "a",
                                    e.source().id(),
                                    "b",
                                    e.target().id(),
                                    "role",
                                    e.role());
                        })
                        .toList();
        for (int i = 0; i < rows.size(); i += 500) {
            index.query(
                    """
                    UNWIND $rows AS item
                    MERGE (a:BiRef {ns:$ns,id:item.a})
                    MERGE (b:BiRef {ns:$ns,id:item.b})
                    MERGE (a)-[:BI_DEP {id:item.id,role:item.role}]->(b)
                    RETURN count(*)
                    """,
                    Map.of("ns", ns, "rows", rows.subList(i, Math.min(i + 500, rows.size()))),
                    10);
        }
        verify(graph);
    }

    void verify(ImpactGraph graph) {
        Set<String> keys = new HashSet<>(graph.edges.keySet());
        String after = "";
        do {
            var rows =
                    index.query(
                            """
                            MATCH (a:BiRef {ns:$ns})-[r:BI_DEP]->(b:BiRef {ns:$ns})
                            WHERE r.id > $after RETURN r.id,a.id,b.id,r.role ORDER BY r.id LIMIT 2000
                            """,
                            Map.of("ns", ns, "after", after),
                            10);
            for (var row : rows) {
                var e = checked(graph, row);
                after = e.id();
                if (!keys.remove(after)) {
                    throw invalid();
                }
            }
            if (rows.size() < 2000) {
                break;
            }
        } while (!keys.isEmpty());
        if (!keys.isEmpty()) {
            throw invalid();
        }
    }

    private static DependencyEdge checked(ImpactGraph graph, tools.jackson.databind.JsonNode row) {
        var edge = graph.edges.get(row.get(0).asString());
        if (edge == null
                || !edge.source().id().equals(row.get(1).asString())
                || !edge.target().id().equals(row.get(2).asString())
                || !edge.role().equals(row.get(3).asString())) {
            throw invalid();
        }
        return edge;
    }

    @Override
    public Map<GraphRef, List<DependencyEdge>> read(ImpactGraph graph, Set<GraphRef> roots) {
        var rows =
                index.query(
                        """
                        UNWIND $ids AS id
                        MATCH p=(root:BiRef {ns:$ns,id:id})<-[:BI_DEP*1..12]-(a:BiRef)
                        WHERE all(n IN nodes(p) WHERE n.ns=$ns)
                        WITH a,last(relationships(p)) AS r
                        RETURN DISTINCT r.id,a.id,endNode(r).id,r.role LIMIT 20001
                        """,
                        Map.of("ns", ns, "ids", roots.stream().map(GraphRef::id).toList()),
                        2);
        if (rows.size() > 20000) {
            throw invalid();
        }
        Map<GraphRef, List<DependencyEdge>> incoming = new HashMap<>();
        Set<GraphRef> reached = new HashSet<>(roots);
        Set<String> seen = new HashSet<>();
        for (var row : rows) {
            var edge = checked(graph, row);
            if (!seen.add(edge.id())) {
                throw invalid();
            }
            incoming.computeIfAbsent(edge.target(), k -> new ArrayList<>()).add(edge);
            reached.add(edge.source());
        }
        // 每个到达节点都要覆盖其全部直接引用，缺边或提前截断时回退。
        for (var ref : reached) {
            if (incoming.getOrDefault(ref, List.of()).size()
                    != graph.incoming.getOrDefault(ref, List.of()).size()) {
                throw invalid();
            }
        }
        return incoming;
    }

    void drop() {
        while (index.query(
                                """
                                MATCH (n:BiRef {ns:$ns}) WITH n LIMIT 1000 DETACH DELETE n RETURN count(*)
                                """,
                                Map.of("ns", ns),
                                10)
                        .get(0)
                        .get(0)
                        .asInt()
                == 1000) {
            // 分批清理，避免长事务。
        }
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("图谱核验失败");
    }
}
