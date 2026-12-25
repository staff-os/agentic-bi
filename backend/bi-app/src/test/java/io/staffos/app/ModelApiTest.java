package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.app.config.ModelCatalog;
import io.staffos.common.Scope;
import io.staffos.semantic.service.SemanticRepository;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

class ModelApiTest extends ApiTestSupport {
    @Autowired ModelCatalog catalog;
    @Autowired QuestionParser parser;
    @Autowired SemanticRepository semantics;
    @Autowired JdbcClient jdbc;
    @Autowired JsonMapper json;
    private static final String BASE = "/api/v1/models";

    @Test
    void routingAndSecretsAreIsolated() throws Exception {
        String admin = token("ada");
        String user = token("sam");
        String tenant = JsonPath.read(body(as(get("/api/v1/auth/me"), admin)), "$.tenant");
        Scope scope = new Scope(tenant, "default", "ada", Set.of("admin"), Map.of(), 3);
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/chat/completions",
                x -> {
                    try (x) {
                        calls.incrementAndGet();
                        var request = json.readTree(x.getRequestBody());
                        if (!"Bearer private-test-key"
                                        .equals(x.getRequestHeaders().getFirst("Authorization"))
                                || "offline".equals(request.path("model").asString())) {
                            x.sendResponseHeaders(503, -1);
                            return;
                        }
                        var reply =
                                Map.of(
                                        "choices",
                                        List.of(
                                                Map.of(
                                                        "message",
                                                        Map.of(
                                                                "content",
                                                                request.path("messages")
                                                                                .path(0)
                                                                                .path("content")
                                                                                .asString("")
                                                                                .contains("意图标签")
                                                                        ? "DISCOVERY"
                                                                        : q(
                                                                                "{'version':'semq/v1','metrics':['gmv'],'time':{'range':'last_week'}}")))),
                                        "usage",
                                        Map.of("total_tokens", 23));
                        byte[] response =
                                json.writeValueAsString(reply).getBytes(StandardCharsets.UTF_8);
                        x.sendResponseHeaders(200, response.length);
                        x.getResponseBody().write(response);
                    }
                });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            String draft =
                    json.writeValueAsString(
                            new ModelCatalog.ModelDraft(
                                    "主模型",
                                    "Custom",
                                    url,
                                    "online",
                                    5,
                                    true,
                                    "private-test-key",
                                    false));
            mvc.perform(as(get(BASE), user)).andExpect(status().isForbidden());
            mvc.perform(json(post(BASE + "/test"), user, draft)).andExpect(status().isForbidden());
            mvc.perform(json(post(BASE + "?revision=0"), user, draft))
                    .andExpect(status().isForbidden());
            mvc.perform(
                            json(
                                    post(BASE + "/test"),
                                    admin,
                                    draft.replace(url, "http://169.254.169.254")))
                    .andExpect(status().isBadRequest());
            mvc.perform(json(post(BASE + "/test"), admin, draft)).andExpect(status().isOk());
            String result = body(json(post(BASE + "?revision=0"), admin, draft));
            assertThat(result)
                    .doesNotContain("private-test-key", "encrypted", "apiKey")
                    .contains("hasKey");
            String id = JsonPath.read(result, "$.models[0].id");
            assertThat(
                            jdbc.sql("SELECT payload FROM llm_catalog WHERE tenant=?")
                                    .param(tenant)
                                    .query(String.class)
                                    .single())
                    .doesNotContain("private-test-key")
                    .contains("v1:");
            String options = body(as(get(BASE + "/options"), user));
            assertThat(options).contains(id).doesNotContain(url, "private-test-key", "online");
            assertThat(
                            catalog.options(
                                            new Scope(
                                                    "other",
                                                    "default",
                                                    "ada",
                                                    Set.of("admin"),
                                                    Map.of(),
                                                    3))
                                    .models())
                    .noneMatch(m -> id.equals(m.id()));
            String keep = draft.replace("private-test-key", "");
            mvc.perform(
                            json(
                                    put(BASE + "/" + id + "?revision=1"),
                                    admin,
                                    keep.replace(url, url + "/changed")))
                    .andExpect(status().isBadRequest());
            mvc.perform(json(put(BASE + "/" + id + "?revision=1"), admin, keep))
                    .andExpect(status().isOk());
            mvc.perform(json(put(BASE + "/" + id + "?revision=1"), admin, keep))
                    .andExpect(status().isConflict());
            String secondary =
                    body(
                            json(
                                    post(BASE + "?revision=2"),
                                    admin,
                                    draft.replace("主模型", "备用测试").replace("online", "offline")));
            String down = JsonPath.read(secondary, "$.models[1].id");
            String route = json.writeValueAsString(new ModelCatalog.ModelRouting(id, down, id));
            mvc.perform(json(put(BASE + "/routing?revision=3"), admin, route))
                    .andExpect(status().isOk());
            assertThat(parse(scope, "", false)).isEqualTo("主模型");
            assertThat(parse(scope, "", true)).isEqualTo("主模型（备用）");
            int before = calls.get();
            assertThat(parse(scope, "rules", false)).isEqualTo("规则引擎");
            assertThat(calls).hasValue(before);
            assertThat(parse(scope, down, false)).isEqualTo("主模型（备用）");
            var list = catalog.overview(scope).models();
            assertThat(list.getFirst().usage().tokens()).isEqualTo(69);
            assertThat(list.getLast().usage().failures()).isEqualTo(2);
            assertThat(parser.classify("从何开始探索", scope, id))
                    .isEqualTo(io.staffos.agent.route.Intent.DISCOVERY);
            assertThat(parser.classify("从何开始探索", scope, "rules"))
                    .isEqualTo(io.staffos.agent.route.Intent.UNKNOWN);
            mvc.perform(
                            json(
                                    put(BASE + "/" + id + "?revision=4"),
                                    admin,
                                    keep.replace("true", "false")))
                    .andExpect(status().isOk());
            assertThat(parse(scope, down, false)).isEqualTo("规则引擎");
            assertThat(catalog.options(scope).routing().query()).isEqualTo("rules");
            String sid = JsonPath.read(body(json(post("/api/v1/sessions"), user, "{}")), "$.id");
            mvc.perform(
                            json(
                                    post("/api/v1/sessions/" + sid + "/messages"),
                                    user,
                                    q("{'text':'GMV','modelId':'" + id + "'}")))
                    .andExpect(status().isBadRequest());
            mvc.perform(as(delete(BASE + "/" + id + "?revision=5"), admin))
                    .andExpect(status().isOk());
            mvc.perform(as(delete(BASE + "/" + down + "?revision=6"), admin))
                    .andExpect(status().isOk());
            assertThat(catalog.overview(scope).models()).isEmpty();
        } finally {
            server.stop(0);
            jdbc.sql("DELETE FROM llm_usage WHERE tenant=?").param(tenant).update();
            jdbc.sql("DELETE FROM llm_catalog WHERE tenant=?").param(tenant).update();
        }
    }

    private String parse(Scope scope, String id, boolean analysis) {
        var result =
                (ParseOutcome.Understood)
                        parser.parse("上周GMV", semantics.current(), scope, Turn.NEW, id, analysis);
        return result.engine();
    }
}
