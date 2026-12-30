package io.staffos.app.intelligence;

import io.staffos.common.Hashing;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 默认使用本地词向量，可单独开启嵌入服务和 pgvector。只索引已授权的目录元数据。 */
@Component
public class VectorIndex {
    private final JdbcTemplate db;
    private final boolean postgres;
    private final EmbeddingSettings settings;
    private final Map<String, Index> cache = new ConcurrentHashMap<>();

    public VectorIndex(
            JdbcTemplate db,
            @Value("${BI_PGVECTOR_ENABLED:false}") boolean postgres,
            EmbeddingSettings settings) {
        this.db = db;
        this.postgres = postgres;
        this.settings = settings;
    }

    record Scores(Map<String, Double> values, String engine, boolean degraded) {}

    private record Index(Map<String, double[]> values, TermVectors local) {}

    Scores scores(CatalogGraph graph, String query, boolean allowRemote, String tenant) {
        if (allowRemote) {
            try {
                return calculate(graph, query, settings.current(tenant));
            } catch (RuntimeException ex) {
                if (ex instanceof io.staffos.agent.nlq.ModelCallTrace.Blocked denied) {
                    if (!denied.allowRules()) {
                        throw denied;
                    }
                    io.staffos.common.OperationContext.outcome(
                            io.staffos.common.OperationContext.Outcome.MODEL_FALLBACK);
                }
                var local = calculate(graph, query, null);
                return new Scores(local.values(), local.engine(), true);
            }
        }
        return calculate(graph, query, null);
    }

    Scores preview(CatalogGraph graph, String query) {
        var index = build(graph, null);
        return local(index, index.local().encode(query), "ngram", false);
    }

    String uniqueLabel(CatalogGraph graph, String query) {
        String ns = Hashing.sha256(graph.namespace() + "local-v2");
        var index = cache.computeIfAbsent(ns, k -> build(graph, null));
        return index.local().uniqueLabel(query);
    }

    private Scores calculate(CatalogGraph graph, String query, @Nullable EmbeddingClient client) {
        String ns =
                Hashing.sha256(
                        graph.namespace()
                                + (client != null
                                        ? "embedding:"
                                                + client.url()
                                                + "|"
                                                + client.model()
                                                + "|"
                                                + client.dimensions()
                                                + "|"
                                                + client.revision()
                                        : "local-v2"));
        if (cache.size() >= 16 && !cache.containsKey(ns)) {
            cache.clear();
        }
        var index = cache.computeIfAbsent(ns, k -> build(graph, client));
        var q =
                client != null
                        ? client.embed(List.of(query)).getFirst()
                        : index.local().encode(query);
        if (index.values().values().stream().anyMatch(v -> v.length != q.length)) {
            throw new IllegalArgumentException("向量维数不一致");
        }
        String engine =
                client != null
                        ? "embedding · " + client.model() + " · " + q.length + " 维"
                        : "ngram";
        if (postgres && !index.values().isEmpty()) {
            try {
                var vector = lookup(ns, q);
                if (!vector.keySet().equals(index.values().keySet())) {
                    db.batchUpdate(
                            "INSERT INTO bi_metric_vectors(namespace,metric,embedding) VALUES"
                                + " (?,?,CAST(? AS vector)) ON CONFLICT(namespace,metric) DO UPDATE"
                                + " SET embedding=EXCLUDED.embedding",
                            index.values().entrySet(),
                            128,
                            (ps, e) -> {
                                ps.setString(1, ns);
                                ps.setString(2, e.getKey());
                                ps.setString(3, Arrays.toString(e.getValue()));
                            });
                    vector = lookup(ns, q);
                }
                if (vector.keySet().equals(index.values().keySet())) {
                    return new Scores(vector, engine + " / pgvector", false);
                }
            } catch (org.springframework.dao.DataAccessException ex) {
                return local(index, q, engine, true);
            }
        }
        return local(index, q, engine, false);
    }

    private Map<String, Double> lookup(String ns, double[] q) {
        Map<String, Double> scores = new LinkedHashMap<>();
        db.query(
                "SELECT metric,1-(embedding <=> CAST(? AS vector)) AS score FROM bi_metric_vectors"
                        + " WHERE namespace=? ORDER BY score DESC",
                (org.springframework.jdbc.core.RowCallbackHandler)
                        rs -> {
                            scores.put(rs.getString(1), rs.getDouble(2));
                        },
                Arrays.toString(q),
                ns);
        return scores;
    }

    private static Scores local(Index index, double[] q, String engine, boolean degraded) {
        Map<String, Double> map = new LinkedHashMap<>();
        index.values().forEach((k, v) -> map.put(k, TermVectors.score(q, v)));
        return new Scores(map, engine + " / local", degraded);
    }

    private Index build(CatalogGraph graph, @Nullable EmbeddingClient client) {
        var docs = graph.documents();
        var local = new TermVectors(docs);
        Map<String, double[]> vectors = new LinkedHashMap<>();
        for (int start = 0; start < docs.size(); start += 32) {
            var batch = docs.subList(start, Math.min(start + 32, docs.size()));
            var texts = batch.stream().map(CatalogGraph.Document::text).toList();
            var encoded =
                    client != null
                            ? client.embed(texts)
                            : batch.stream().map(local::document).toList();
            for (int i = 0; i < batch.size(); i++) {
                vectors.put(batch.get(i).key(), encoded.get(i));
            }
        }
        return new Index(vectors, local);
    }
}
