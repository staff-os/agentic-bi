package io.staffos.app.intelligence;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** 图数据库仅存命名空间和关系标识。返回时再次与当前权限投影求交。 */
@Component
public class GraphIndex {
    private final String url;
    private final String auth;
    private final Set<String> indexed = ConcurrentHashMap.newKeySet();

    public GraphIndex(
            @Value("${BI_NEO4J_URL:}") String url,
            @Value("${BI_NEO4J_USER:neo4j}") String user,
            @Value("${BI_NEO4J_PASSWORD:}") String password) {
        this.url = url;
        auth =
                password.isBlank()
                        ? ""
                        : "Basic "
                                + Base64.getEncoder()
                                        .encodeToString(
                                                (user + ":" + password)
                                                        .getBytes(StandardCharsets.UTF_8));
    }

    record Links(List<CatalogGraph.Edge> edges, String engine, boolean degraded) {}

    Links links(CatalogGraph graph, String root, int depth) {
        var local = graph.neighborhood(root, depth);
        if (url.isBlank() || local.isEmpty()) {
            return new Links(local, "local", false);
        }
        try {
            String ns = graph.namespace();
            if (!indexed.contains(ns)) {
                query(
                        """
                        UNWIND $edges AS e
                        MERGE (a:BiTerm {ns:$ns, id:e.source})
                        MERGE (b:BiTerm {ns:$ns, id:e.target})
                        MERGE (a)-[:BI_LINK {kind:e.relation}]->(b)
                        RETURN count(*)\
                        """,
                        Map.of("ns", ns, "edges", graph.edges()));
                if (indexed.size() > 128) {
                    indexed.clear();
                }
                indexed.add(ns);
            }
            var result =
                    query(
                            """
                            MATCH (root:BiTerm {ns:$ns,id:$root})-[:BI_LINK*0..1]-(n:BiTerm)
                            WHERE n.ns=$ns AND ($depth=2 OR n=root)
                            MATCH (n)-[r:BI_LINK]-(other:BiTerm)
                            WHERE other.ns=$ns
                            RETURN DISTINCT startNode(r).id,endNode(r).id,r.kind\
                            """,
                            Map.of("ns", ns, "root", root, "depth", depth));
            var valid = new HashSet<>(local);
            List<CatalogGraph.Edge> edges = new ArrayList<>();
            for (var row : result) {
                var edge =
                        new CatalogGraph.Edge(
                                row.get(0).asString(),
                                row.get(1).asString(),
                                row.get(2).asString());
                if (valid.remove(edge)) {
                    edges.add(edge);
                }
            }
            if (valid.isEmpty()) {
                return new Links(edges, "neo4j", false);
            }
            indexed.remove(ns);
        } catch (RuntimeException ex) {
            indexed.remove(graph.namespace());
        }
        return new Links(local, "local", true);
    }

    private JsonNode query(String statement, Map<String, Object> parameters) {
        return query(statement, parameters, 10);
    }

    boolean configured() {
        return !url.isBlank();
    }

    JsonNode query(String statement, Map<String, Object> parameters, int timeout) {
        var result =
                JsonPost.send(
                        url,
                        auth,
                        Map.of("statement", statement, "parameters", parameters),
                        timeout);
        if (!result.path("errors").isEmpty() || !result.at("/data/values").isArray()) {
            throw new IllegalStateException("图查询失败");
        }
        return result.at("/data/values");
    }
}
