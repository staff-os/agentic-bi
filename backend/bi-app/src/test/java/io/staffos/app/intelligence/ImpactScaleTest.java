package io.staffos.app.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.graph.AssetDependencySource.Asset;
import io.staffos.graph.AssetDependencySource.Binding;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.graph.GraphRef;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 使用独立命名空间对照本地与 Neo4j 的反向遍历，不改动应用批次。 */
class ImpactScaleTest {
    private static final System.Logger LOG = System.getLogger(ImpactScaleTest.class.getName());

    @Test
    @EnabledIfEnvironmentVariable(
            named = "BI_TEST_GRAPH_URL",
            matches = "http://127[.]0[.]0[.]1:[0-9]+/db/neo4j/query/v2")
    void thousandMetricsAndTenThousandWidgets() {
        var base = DemoModel.load(LocalDate.of(2026, 12, 15));
        var seed = base.metric("gmv").orElseThrow();
        var caliber = base.caliber("gmv@v2").orElseThrow();
        var builder = base.toBuilder();
        var assets = new ArrayList<Asset>();
        for (int i = 0; i < 1000; i++) {
            String key = "bench_" + i;
            builder.putMetric(
                    new Metric(
                            key,
                            key,
                            List.of(),
                            "",
                            seed.domain(),
                            seed.type(),
                            seed.unit(),
                            seed.format(),
                            seed.polarity(),
                            key + "@v1",
                            "team",
                            List.of(),
                            false));
            builder.putCaliber(
                    new MetricCaliber(
                            key + "@v1",
                            key,
                            1,
                            caliber.dataset(),
                            caliber.aggregation(),
                            null,
                            null,
                            caliber.filters(),
                            caliber.timeField(),
                            caliber.additivity(),
                            "",
                            null,
                            null,
                            CaliberStatus.ACTIVE,
                            null,
                            null,
                            null,
                            null,
                            null));
            var bindings = new ArrayList<Binding>();
            for (int j = 0; j < 10; j++) {
                var input = SemanticQuery.MetricRef.of(j == 0 ? "gmv" : key);
                var q =
                        new SemanticQuery(
                                "semq/v1",
                                null,
                                List.of(input),
                                List.of(),
                                List.of(),
                                null,
                                null,
                                null,
                                List.of(),
                                null,
                                null);
                bindings.add(new Binding("w" + j, "图表" + j, q, List.of()));
            }
            assets.add(
                    new Asset(
                            new GraphRef("dashboard", key),
                            key,
                            "sam",
                            true,
                            "1",
                            bindings,
                            null,
                            List.of()));
        }
        var model = builder.build();
        long started = System.nanoTime();
        var graph = GraphProjector.build(model, Map.of(), Set.of("ds_trade"), assets);
        var remote =
                new Neo4jGraphReader(
                        new GraphIndex(
                                System.getenv("BI_TEST_GRAPH_URL"),
                                "neo4j",
                                System.getenv("BI_TEST_GRAPH_PASSWORD")),
                        UUID.randomUUID().toString());
        try {
            remote.write(graph);
            long build = (System.nanoTime() - started) / 1000000;
            var roots = Set.of(new GraphRef("metric", "gmv"));
            var reference = walk(graph, roots, GraphReader.LOCAL);
            assertThat(reference).hasSize(1001);
            long[] local = new long[20];
            long[] neo = new long[20];
            for (int i = 0; i < 20; i++) {
                long t = System.nanoTime();
                var a = walk(graph, roots, GraphReader.LOCAL);
                local[i] = (System.nanoTime() - t) / 1000000;
                t = System.nanoTime();
                var b = walk(graph, roots, remote);
                neo[i] = (System.nanoTime() - t) / 1000000;
                assertThat(b).isEqualTo(a);
            }
            Arrays.sort(local);
            Arrays.sort(neo);
            LOG.log(
                    System.Logger.Level.INFO,
                    "图谱基准，边数 {0}，构建 {1} ms，本地 P50/P95 {2}/{3} ms，Neo4j P50/P95 {4}/{5} ms",
                    graph.edges.size(),
                    build,
                    local[9],
                    local[18],
                    neo[9],
                    neo[18]);
        } finally {
            remote.drop();
        }
    }

    private static Map<GraphRef, Set<String>> walk(
            ImpactGraph graph, Set<GraphRef> roots, GraphReader reader) {
        var paths = new ImpactPaths(graph, DemoModel.steward("sam"), new PermissionEngine());
        paths.collect(roots, reader.read(graph, roots));
        assertThat(paths.incomplete()).isFalse();
        return paths.paths();
    }
}
