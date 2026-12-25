package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.app.intelligence.Discovery;
import io.staffos.app.intelligence.GraphIndex;
import io.staffos.app.intelligence.VectorIndex;
import io.staffos.common.Scope;
import io.staffos.semantic.service.SemanticRepository;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PhaseThreeApiTest extends ApiTestSupport {
    @Autowired JsonMapper json;
    @Autowired SemanticRepository semantics;
    @Autowired QuestionParser parser;
    @Autowired JdbcTemplate jdbc;
    @Autowired io.staffos.app.config.DataSourceProperties dataSourceProperties;
    private static final String MCP = "/api/v1/mcp";

    @Test
    void discoveryAndGraphRespectVisibility() throws Exception {
        String sam = token("sam");
        String guest = token("guest");
        mvc.perform(as(get("/api/v1/semantic/discover").param("q", "按渠道查看"), sam))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].reason").value("图谱关联"));
        mvc.perform(as(get("/api/v1/semantic/discover").param("q", "销售收入"), sam))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].key").value("gmv"));
        assertThat(body(as(get("/api/v1/semantic/discover").param("q", "销售收入"), guest)))
                .doesNotContain("gmv");
        mvc.perform(as(get("/api/v1/semantic/metrics/gmv/graph"), guest))
                .andExpect(status().isNotFound());
        String graph = body(as(get("/api/v1/semantic/metrics/order_cnt/graph?depth=2"), guest));
        assertThat(graph)
                .contains("dataset:ds_trade", "dimension:channel")
                .doesNotContain("metric:gmv", "stock_qty", "top_buyer_phone");
        var who = new Scope("t1", "w1", "sam", Set.of("admin"), Map.of(), 3);
        var clarification = (ParseOutcome.Clarify) parser.parse("下单笔数", semantics.current(), who);
        assertThat(clarification.options().getFirst().value()).isEqualTo("订单数");
    }

    @Test
    void denseMatchesDoNotRecommendInventoryForSales() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/embed",
                exchange -> {
                    try (exchange) {
                        var input = json.readTree(exchange.getRequestBody()).path("input");
                        var rows =
                                java.util.stream.IntStream.range(0, input.size())
                                        .mapToObj(
                                                i -> Map.of("index", i, "embedding", List.of(1, 0)))
                                        .toList();
                        var data = json.writeValueAsBytes(Map.of("data", rows));
                        exchange.sendResponseHeaders(200, data.length);
                        exchange.getResponseBody().write(data);
                    }
                });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/embed";
            var service =
                    new Discovery(
                            semantics,
                            new VectorIndex(
                                    jdbc,
                                    false,
                                    new io.staffos.app.intelligence.EmbeddingSettings(
                                            jdbc, dataSourceProperties, url, "demo", "")),
                            new GraphIndex("", "", ""));
            var scope = new Scope("t1", "w1", "sam", Set.of("admin"), Map.of(), 3);
            var all = service.search(scope, "销售额");
            assertThat(all.engine()).contains("embedding");
            assertThat(all.items()).extracting(Discovery.MetricMatch::key).contains("stock_qty");
            assertThat(service.recommend(semantics.current(), scope, "销售额", true))
                    .contains("gmv", "order_cnt")
                    .doesNotContain("stock_qty");
            assertThat(service.recommend(semantics.current(), scope, "期末库存", true))
                    .containsExactly("stock_qty");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void embeddingUsesAuthorizedDocumentsAndFallsBackOnFailure() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger calls = new AtomicInteger();
        server.createContext(
                "/embed",
                x -> {
                    try (x) {
                        calls.incrementAndGet();
                        var req = json.readTree(x.getRequestBody());
                        if (req.toString().contains("gmv")
                                || !"Bearer fixture-only"
                                        .equals(x.getRequestHeaders().getFirst("Authorization"))) {
                            x.sendResponseHeaders(400, -1);
                            return;
                        }
                        var rows = new java.util.ArrayList<Object>();
                        for (JsonNode n : req.path("input")) {
                            rows.add(
                                    Map.of(
                                            "index",
                                            rows.size(),
                                            "embedding",
                                            n.asString().contains("order_cnt")
                                                            || n.asString().equals("未知业务词")
                                                    ? List.of(1, 0)
                                                    : List.of(0, 1)));
                        }
                        byte[] data = json.writeValueAsBytes(Map.of("data", rows));
                        x.sendResponseHeaders(200, data.length);
                        x.getResponseBody().write(data);
                    }
                });
        server.start();
        var guest =
                new Scope("t1", "w", "guest", Set.of("viewer"), Map.of("area", List.of("华东")), 0);
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        var index =
                new Discovery(
                        semantics,
                        new VectorIndex(
                                jdbc,
                                false,
                                new io.staffos.app.intelligence.EmbeddingSettings(
                                        jdbc,
                                        dataSourceProperties,
                                        url + "/embed",
                                        "demo",
                                        "fixture-only")),
                        new GraphIndex(url + "/graph", "", ""));
        try {
            var found = index.search(guest, "未知业务词");
            assertThat(found.items().getFirst().key()).isEqualTo("order_cnt");
            assertThat(found.engine()).contains("embedding");
            assertThat(index.neighborhood(guest, "order_cnt", 2).degraded()).isTrue();
            assertThat(calls).hasValue(2);
        } finally {
            server.stop(0);
        }
        assertThat(index.search(guest, "下单笔数").degraded()).isTrue();
    }

    @Test
    void seriesUsesJavaAndRequiresVisibleMetric() throws Exception {
        String url = "/api/v1/analysis/series";
        String request = q("{'metric':'gmv','grain':'day','history':28,'horizon':4,'filters':[]}");
        mvc.perform(json(post(url), token("guest"), request)).andExpect(status().isNotFound());
        mvc.perform(json(post(url), token("sam"), request.replace("28", "2")))
                .andExpect(status().isBadRequest());
        mvc.perform(json(post(url), token("sam"), request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.analysis.forecast.length()").value(4))
                .andExpect(jsonPath("$.analysis.test.trials").value(4096));
        mvc.perform(as(get(url), token("sam"))).andExpect(jsonPath("$.enabled").value(true));
    }

    private JsonNode rpc(String token, String method, Map<String, Object> params) throws Exception {
        String response =
                body(
                        json(
                                post(MCP),
                                token,
                                json.writeValueAsString(
                                        Map.of(
                                                "jsonrpc", "2.0", "id", "case", "method", method,
                                                "params", params))));
        return json.readTree(response);
    }

    private JsonNode tool(String token, String name, Map<String, Object> args) throws Exception {
        return rpc(token, "tools/call", Map.of("name", name, "arguments", args));
    }

    @Test
    void transportAndToolBoundaries() throws Exception {
        var sam = token("sam");
        var request = q("{'jsonrpc':'2.0','method':'notifications/initialized'}");
        mvc.perform(post(MCP).contentType("application/json").content(request))
                .andExpect(status().isUnauthorized());
        mvc.perform(json(post(MCP), sam, request)).andExpect(status().isAccepted());
        mvc.perform(json(post(MCP), sam, request).header("Origin", "https://outside.example"))
                .andExpect(status().isForbidden());
        mvc.perform(json(post(MCP), sam, request).header("MCP-Protocol-Version", "invalid"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(get(MCP), sam)).andExpect(status().isMethodNotAllowed());
        assertThat(rpc(sam, "initialize", Map.of()).at("/result/protocolVersion").asString())
                .isEqualTo("2025-06-18");
        assertThat(rpc(sam, "tools/list", Map.of()).toString())
                .contains(
                        "semantic_query", "metric_catalog", "plan_attribution", "series_insights");
        var insights =
                tool(
                                sam,
                                "series_insights",
                                Map.of(
                                        "metric", "gmv", "grain", "week", "history", 8, "horizon",
                                        3))
                        .at("/result/structuredContent");
        assertThat(insights.path("future").size()).isEqualTo(3);
        assertThat(insights.at("/analysis/test/trials").asInt()).isEqualTo(70);
        assertThat(rpc(sam, "other", Map.of()).at("/error/code").asInt()).isEqualTo(-32601);
        assertThat(tool(sam, "raw_sql", Map.of()).at("/error/code").asInt()).isEqualTo(-32602);
        assertThat(tool(sam, "metric_catalog", Map.of("tenant", "other")).at("/error/code").asInt())
                .isEqualTo(-32602);
        var args =
                Map.<String, Object>of(
                        "query",
                        Map.of(
                                "version",
                                "semq/v1",
                                "metrics",
                                List.of("gmv"),
                                "dimensions",
                                List.of("area")));
        var result = tool(token("alice"), "semantic_query", args);
        assertThat(result.at("/result/structuredContent/rows").toString())
                .contains("华东")
                .doesNotContain("华南");
        assertThat(result.toString()).doesNotContain("SELECT", "sqlHash");
        assertThat(tool(token("guest"), "semantic_query", args).at("/result/isError").asBoolean())
                .isTrue();
    }

    @Test
    void attributionRequiresInteractiveApproval() throws Exception {
        String sam = token("sam");
        var plan =
                tool(sam, "plan_attribution", Map.of("question", "为什么上周华东GMV下滑了"))
                        .at("/result/structuredContent");
        var ids =
                Map.<String, Object>of(
                        "planId",
                        plan.get("planId").asString(),
                        "sessionId",
                        plan.get("sessionId").asString());
        assertThat(
                        tool(sam, "attribution_result", ids)
                                .at("/result/structuredContent/status")
                                .asString())
                .isEqualTo("awaiting_confirmation");
        assertThat(tool(token("bob"), "attribution_result", ids).at("/result/isError").asBoolean())
                .isTrue();
        mvc.perform(as(post("/api/v1/plans/" + ids.get("planId") + "/confirm"), sam))
                .andExpect(status().isAccepted());
        for (int i = 0; i < 60; i++) {
            var status = tool(sam, "attribution_result", ids).at("/result/structuredContent");
            if (status.path("status").asString("").equals("complete")) {
                assertThat(status.path("checkedFigures").asInt()).isPositive();
                return;
            }
            Thread.sleep(150);
        }
        throw new AssertionError("归因未在时限内通过审查");
    }
}
