package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.app.config.ModelCatalog;
import io.staffos.app.diagnostics.ModelReport;
import io.staffos.app.diagnostics.ModelReport.ModelOperationsReport;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.semantic.service.SemanticRepository;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:model_operations;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH")
class ModelOperationsApiTest extends IsolatedApiTestSupport {
    private static final String MODELS = "/api/v1/models";
    private static final String REPORT = "/api/v1/diagnostics/models";
    private static final String PRICE = REPORT + "/prices";
    private final Scope tenant = new Scope("t1", "w1", "ada", Set.of("admin"), Map.of(), 3);
    @Autowired JsonMapper mapper;
    @Autowired QuestionParser parser;
    @Autowired SemanticRepository semantics;
    @Autowired ModelReport reports;

    private String draft(String url, String model) {
        return mapper.writeValueAsString(
                new ModelCatalog.ModelDraft(
                        "问数助理", "Custom", url, model, 5, true, "hidden-key", false));
    }

    private String price(String key, int revision, int input) {
        return mapper.writeValueAsString(
                Map.of(
                        "versionKey",
                        key,
                        "revision",
                        revision,
                        "inputRate",
                        input,
                        "outputRate",
                        10));
    }

    private ModelOperationsReport waitFor(long count) throws Exception {
        for (int i = 0; i < 150; i++) {
            var report = reports.overview(tenant, 24);
            if (report.summary().calls() >= count) {
                return report;
            }
            Thread.sleep(40);
        }
        throw new AssertionError("未收到调用计量");
    }

    private void parse() {
        parser.parse("上周GMV", semantics.current(tenant), tenant);
    }

    @Test
    void actualTransportAndInvalidPayloadAreDistinguishedAndOldCostsStayFixed() throws Exception {
        String admin = token("ada");
        String analyst = token("alice");
        mvc.perform(as(get(REPORT), analyst)).andExpect(status().isForbidden());
        mvc.perform(as(get(REPORT + "?hours=999"), admin)).andExpect(status().isBadRequest());
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/chat/completions",
                exchange -> {
                    try (exchange) {
                        exchange.getRequestBody().readAllBytes();
                        int call = calls.incrementAndGet();
                        if (call == 6) {
                            exchange.sendResponseHeaders(429, -1);
                            return;
                        }
                        var content =
                                (call == 2 || call == 3)
                                        ? "invalid-body"
                                        : q(
                                                "{'version':'semq/v1','metrics':['gmv'],'time':{'range':'last_week'}}");
                        var usage =
                                switch (call) {
                                    case 4 -> Map.of("total_tokens", 30);
                                    case 5 ->
                                            Map.of(
                                                    "prompt_tokens",
                                                    20,
                                                    "completion_tokens",
                                                    10,
                                                    "total_tokens",
                                                    999);
                                    default ->
                                            Map.of(
                                                    "prompt_tokens",
                                                    20,
                                                    "completion_tokens",
                                                    10,
                                                    "total_tokens",
                                                    30);
                                };
                        var data =
                                mapper.writeValueAsBytes(
                                        Map.of(
                                                "choices",
                                                List.of(
                                                        Map.of(
                                                                "message",
                                                                Map.of("content", content))),
                                                "usage",
                                                usage));
                        exchange.sendResponseHeaders(200, data.length);
                        exchange.getResponseBody().write(data);
                    }
                });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            String saved =
                    body(json(post(MODELS + "?revision=0"), admin, draft(url, "version-one")));
            String id = JsonPath.read(saved, "$.models[0].id");
            String key = JsonPath.read(body(as(get(REPORT), admin)), "$.versions[0].versionKey");
            var other = new Scope("another", "w1", "ada", Set.of("admin"), Map.of(), 3);
            assertThatThrownBy(() -> reports.update(other, key, 0, BigDecimal.ONE, BigDecimal.ONE))
                    .isInstanceOf(BiException.class);
            mvc.perform(json(put(PRICE), analyst, price(key, 0, 2)))
                    .andExpect(status().isForbidden());
            mvc.perform(json(put(PRICE), admin, price(key, 0, -1)))
                    .andExpect(status().isBadRequest());
            mvc.perform(json(put(PRICE), admin, price(key, 0, 2))).andExpect(status().isOk());
            mvc.perform(json(put(PRICE), admin, price(key, 0, 99)))
                    .andExpect(status().isConflict());
            body(
                    json(
                            put(MODELS + "/routing?revision=1"),
                            admin,
                            mapper.writeValueAsString(
                                    new ModelCatalog.ModelRouting(id, id, "rules"))));
            parse();
            assertThat(waitFor(1).summary().cost()).isEqualByComparingTo("0.00014");
            mvc.perform(json(put(PRICE), admin, price(key, 1, 4))).andExpect(status().isOk());
            parse();
            var s = waitFor(3).summary();
            assertThat(s.invalid()).isEqualTo(2);
            assertThat(s.retries()).isOne();
            assertThat(s.fallbacks()).isOne();
            assertThat(s.priced()).isEqualTo(3);
            assertThat(s.cost()).isEqualByComparingTo("0.00050");
            parse();
            parse();
            parse();
            s = waitFor(6).summary();
            assertThat(s.limited()).isOne();
            assertThat(s.reported()).isEqualTo(4);
            assertThat(s.tokens()).isEqualTo(120);
            assertThat(s.priced()).isEqualTo(3);
            assertThat(s.perDelivery()).isNull();
            assertThat(calls).hasValue(6);
            verifyOperation(admin, analyst);
            body(json(put(MODELS + "/" + id + "?revision=2"), admin, draft(url, "version-two")));
            var versions = reports.overview(tenant, 24).versions();
            assertThat(versions).hasSize(2);
            assertThat(versions.getFirst().versionKey()).isNotEqualTo(key);
            assertThat(versions.getFirst().price()).isNull();
            assertThat(versions.getLast().stats().calls()).isEqualTo(6);
            assertThat(versions.getLast().current()).isFalse();
            assertThat(versions.getLast().name()).isEqualTo("问数助理 · 历史配置");
            mvc.perform(as(delete(MODELS + "/" + id + "?revision=3"), admin))
                    .andExpect(status().isOk());
            assertThat(body(as(get(REPORT), admin))).doesNotContain("问数助理");
            assertThat(reports.overview(other, 24).summary().calls()).isZero();
            assertThat(body(as(get(REPORT), admin)))
                    .doesNotContain(
                            url,
                            "version-one",
                            "version-two",
                            "hidden-key",
                            "invalid-body",
                            "GMV",
                            "gmv",
                            "alice");
        } finally {
            server.stop(0);
        }
    }

    private void verifyOperation(String admin, String analyst) throws Exception {
        String sid = JsonPath.read(body(json(post("/api/v1/sessions"), analyst, "{}")), "$.id");
        String url = "/api/v1/sessions/" + sid;
        String operation =
                JsonPath.read(
                        body(json(post(url + "/messages"), analyst, q("{'text':'上周GMV'}"))),
                        "$.operationId");
        for (int i = 0; i < 200; i++) {
            var events = list(body(as(get(url + "/history"), analyst)), "$");
            if (!events.isEmpty() && "turn_done".equals(events.getLast().get("type"))) {
                var seq = events.getLast().get("seq");
                String receipt =
                        mapper.writeValueAsString(
                                Map.of("seq", seq, "kind", "rendered", "mode", "live"));
                mvc.perform(
                                json(
                                        post(
                                                "/api/v1/diagnostics/operations/"
                                                        + operation
                                                        + "/receipt"),
                                        analyst,
                                        receipt))
                        .andExpect(status().isNoContent());
                var summary = waitFor(7).summary();
                assertThat(summary.operations()).isOne();
                assertThat(summary.delivered()).isOne();
                assertThat(summary.perDelivery()).isEqualByComparingTo("0.00018");
                mvc.perform(as(delete(url), analyst)).andExpect(status().isNoContent());
                assertThat(body(as(get(REPORT), admin))).doesNotContain(operation);
                return;
            }
            Thread.sleep(40);
        }
        throw new AssertionError("没有收到会话终态");
    }
}
