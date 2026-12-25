package io.staffos.app.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.graph.AssetDependencySource.Asset;
import io.staffos.graph.AssetDependencySource.Binding;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.graph.GraphRef;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ImpactPathsTest {
    @Test
    void compositeAndPersonalScheduleRespectCaliberVersion() {
        var base = DemoModel.load(LocalDate.of(2026, 12, 15));
        var seed = base.metric("gmv").orElseThrow();
        var composite =
                new io.staffos.semantic.model.Metric(
                        "avg_order",
                        "客单价",
                        List.of(),
                        "",
                        "trade",
                        io.staffos.semantic.model.Enums.MetricType.COMPOSITE,
                        seed.unit(),
                        seed.format(),
                        seed.polarity(),
                        "avg_order@v1",
                        "sam",
                        List.of("gmv", "order_cnt"),
                        false);
        var model =
                base.toBuilder()
                        .putMetric(composite)
                        .putCaliber(
                                io.staffos.metrics.Definition.composite("gmv / order_cnt")
                                        .toCaliber(
                                                "avg_order",
                                                1,
                                                "",
                                                "",
                                                io.staffos.semantic.model.Enums.CaliberStatus
                                                        .ACTIVE,
                                                "sam"))
                        .putUserMemory(
                                new io.staffos.semantic.model.UserMemory(
                                        "sam", Map.of("pay_cvr", "pay_cvr@v1"), Map.of()))
                        .build();
        var graph =
                GraphProjector.build(
                        model,
                        Map.of(),
                        Set.of("ds_trade"),
                        List.of(
                                asset("schedule", "custom", List.of(widget("", "pay_cvr", null))),
                                asset(
                                        "analysis",
                                        "derived",
                                        List.of(widget("", "avg_order", null)))));
        var paths = new ImpactPaths(graph, DemoModel.steward("sam"), new PermissionEngine());
        paths.collect(Set.of(GraphRef.field("ds_trade", "is_test_account")), graph.incoming);
        assertThat(paths.paths()).doesNotContainKey(new GraphRef("schedule", "custom"));
        assertThat(paths.paths().get(new GraphRef("analysis", "derived"))).hasSize(2);
        var denied = new ImpactPaths(graph, DemoModel.guest("sam"), new PermissionEngine());
        denied.collect(Set.of(GraphRef.field("ds_trade", "is_test_account")), graph.incoming);
        assertThat(denied.paths())
                .doesNotContainKeys(
                        new GraphRef("analysis", "derived"), new GraphRef("metric", "gmv"));
    }

    private static Binding widget(String id, String metric, String version) {
        var ref = new SemanticQuery.MetricRef(metric, version, null);
        return new Binding(
                id,
                "图表" + id,
                new SemanticQuery(
                        "semq/v1",
                        null,
                        List.of(ref),
                        List.of(),
                        List.of(),
                        null,
                        null,
                        null,
                        List.of(),
                        null,
                        null),
                List.of());
    }

    private static Asset asset(String kind, String key, List<Binding> bindings) {
        return new Asset(
                new GraphRef(kind, key),
                key,
                "sam",
                !kind.equals("draft"),
                "1",
                bindings,
                null,
                List.of());
    }

    private static Asset sub(String key, String widget) {
        return new Asset(
                new GraphRef("subscription", key),
                key,
                "sam",
                false,
                "1",
                List.of(),
                "board",
                List.of(widget));
    }

    @Test
    void followsPublishedSelectionAndPreservesSeparatePaths() {
        var model = DemoModel.load(LocalDate.of(2026, 12, 15));
        var assets =
                List.of(
                        asset(
                                "dashboard",
                                "board",
                                List.of(
                                        widget("one", "gmv", null),
                                        widget("two", "pay_cvr", "pay_cvr@v1"),
                                        widget("three", "gmv", null))),
                        asset("draft", "board", List.of(widget("new", "refund_amount", null))),
                        sub("yes", "one"),
                        sub("no", "two"),
                        asset("alert", "alert", List.of(widget("", "gmv", null))),
                        asset("schedule", "schedule", List.of(widget("", "pay_cvr", null))));
        var g = GraphProjector.build(model, Map.of(), Set.of("ds_trade"), assets);
        var paths = new ImpactPaths(g, DemoModel.steward("sam"), new PermissionEngine());
        var onlyOne =
                LineageService.trace(
                        g,
                        new ImpactPaths(g, DemoModel.steward("sam"), new PermissionEngine()),
                        new LineageService.LineageTarget(
                                "subscription", "yes", null, null, null, null));
        assertThat(onlyOne.graph().nodes())
                .extracting(ImpactService.ImpactNode::name)
                .contains("图表one", "GMV", "board", "yes")
                .doesNotContain("图表two", "图表three", "no");
        var pinned =
                LineageService.trace(
                        g,
                        new ImpactPaths(g, DemoModel.steward("sam"), new PermissionEngine()),
                        new LineageService.LineageTarget(
                                "dashboard", "board", null, null, "two", 1L));
        assertThat(pinned.graph().nodes())
                .extracting(ImpactService.ImpactNode::name)
                .contains("图表two", "pay_cvr@v1", "no")
                .doesNotContain("图表one", "yes", "GMV");
        paths.collect(Set.of(GraphRef.field("ds_trade", "is_test_account")), g.incoming, true);
        var network = paths.network();
        var subscription = new GraphRef("subscription", "yes").id();
        assertThat(network.routes())
                .filteredOn(r -> r.getLast().equals(subscription))
                .singleElement()
                .satisfies(r ->
                        assertThat(r)
                                .containsExactly(
                                        new GraphRef("dataset", "ds_trade").id(),
                                        GraphRef.field("ds_trade", "is_test_account").id(),
                                        new GraphRef("caliber", "gmv@v2").id(),
                                        new GraphRef("metric", "gmv").id(),
                                        new GraphRef("widget", "dashboard/board/1/one").id(),
                                        new GraphRef("dashboard", "board").id(),
                                        subscription));
        assertThat(network.nodes())
                .extracting(ImpactService.ImpactNode::id)
                .doesNotContain(new GraphRef("subscription", "no").id());
        assertThat(paths.paths())
                .containsKeys(
                        new GraphRef("subscription", "yes"),
                        new GraphRef("alert", "alert"),
                        new GraphRef("schedule", "schedule"))
                .doesNotContainKey(new GraphRef("subscription", "no"));
        assertThat(paths.paths().get(new GraphRef("dashboard", "board"))).hasSize(2);
        assertThat(paths.paths().get(new GraphRef("subscription", "yes"))).hasSize(1);
        var draft = new ImpactPaths(g, DemoModel.steward("sam"), new PermissionEngine());
        draft.collect(Set.of(new GraphRef("metric", "refund_amount")), g.incoming);
        assertThat(draft.paths())
                .containsKey(new GraphRef("draft", "board"))
                .doesNotContainKey(new GraphRef("subscription", "yes"));
        assertThat(g.labels).doesNotContainKey(new GraphRef("metric", "stock_qty"));
        var other = new ImpactPaths(g, DemoModel.steward("someone"), new PermissionEngine());
        other.collect(Set.of(GraphRef.field("ds_trade", "is_test_account")), g.incoming, true);
        assertThat(other.network().nodes())
                .extracting(ImpactService.ImpactNode::kind)
                .doesNotContain("draft", "subscription");
        assertThat(other.paths().keySet())
                .noneMatch(r -> r.type().equals("draft") || r.type().equals("subscription"));
    }
}
