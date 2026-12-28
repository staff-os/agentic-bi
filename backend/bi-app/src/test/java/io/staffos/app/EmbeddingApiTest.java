package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import io.staffos.app.intelligence.EmbeddingSettings;
import io.staffos.app.intelligence.EmbeddingSettings.EmbeddingDraft;
import io.staffos.common.Scope;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties =
                "spring.datasource.url=jdbc:h2:mem:embed;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH")
class EmbeddingApiTest extends IsolatedApiTestSupport {
    private static final String BASE = "/api/v1/models/embedding";
    @Autowired EmbeddingSettings settings;
    @Autowired JsonMapper json;
    @Autowired JdbcTemplate jdbc;

    @Test
    void tenantOverrideAndIndexIsolation() throws Exception {
        var admin = token("ada");
        var analyst = token("sam");
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/embeddings",
                exchange -> {
                    try (exchange) {
                        calls.incrementAndGet();
                        if (exchange.getRequestHeaders().containsKey("Upgrade")) {
                            exchange.sendResponseHeaders(400, -1);
                            return;
                        }
                        if (!"Bearer test-only"
                                .equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                            exchange.sendResponseHeaders(401, -1);
                            return;
                        }
                        var body = json.readTree(exchange.getRequestBody());
                        var list = new ArrayList<Object>();
                        var input = body.path("input");
                        for (int i = input.size() - 1; i >= 0; i--) {
                            boolean broken = body.path("model").asString().equals("bad");
                            list.add(
                                    Map.of(
                                            "index",
                                            i,
                                            "embedding",
                                            broken && i == 0 ? List.of(1) : List.of(0, 1, 2)));
                        }
                        byte[] bytes = json.writeValueAsBytes(Map.of("data", list));
                        exchange.sendResponseHeaders(200, bytes.length);
                        exchange.getResponseBody().write(bytes);
                    }
                });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/";
            var draft = new EmbeddingDraft(url, "embedding-a", 5, true, "test-only", false);
            String dto = json.writeValueAsString(draft);
            String keep = dto.replace("test-only", "");
            mvc.perform(as(get(BASE), analyst)).andExpect(status().isForbidden());
            mvc.perform(json(post(BASE + "/test?revision=0"), analyst, dto))
                    .andExpect(status().isForbidden());
            mvc.perform(json(put(BASE + "?revision=0"), analyst, dto))
                    .andExpect(status().isForbidden());
            mvc.perform(json(post(BASE + "/test?revision=0"), admin, dto))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.dimensions").value(3));
            assertThat(calls.get()).isEqualTo(1);
            mvc.perform(as(get(BASE), admin)).andExpect(jsonPath("$.revision").value(0));
            String saved = body(json(put(BASE + "?revision=0"), admin, dto));
            assertThat(saved)
                    .contains("v1/embeddings", "embedding-a", "hasKey")
                    .doesNotContain("test-only", "apiKey");
            assertThat(jdbc.queryForObject("SELECT key_cipher FROM embedding_config", String.class))
                    .startsWith("v1:")
                    .doesNotContain("test-only");
            var other = new Scope("elsewhere", "w", "ada", Set.of("admin"), Map.of(), 3);
            assertThat(settings.get(other).revision()).isZero();
            assertThat(body(as(get("/api/v1/models/options"), analyst)))
                    .doesNotContain("embedding-a");
            mvc.perform(json(put(BASE + "?revision=0"), admin, keep))
                    .andExpect(status().isConflict());
            mvc.perform(json(put(BASE + "?revision=1"), admin, keep.replace(url, url + "other/")))
                    .andExpect(status().isBadRequest());
            mvc.perform(json(put(BASE + "?revision=1"), admin, keep.replace("embedding-a", "bad")))
                    .andExpect(status().isBadRequest());
            mvc.perform(as(get(BASE), admin))
                    .andExpect(jsonPath("$.model").value("embedding-a"))
                    .andExpect(jsonPath("$.revision").value(1));
            var search = "/api/v1/semantic/discover?q=gmv";
            assertThat(body(as(get(search), analyst))).contains("embedding-a");
            int first = calls.get();
            assertThat(body(as(get(search), analyst))).contains("embedding-a");
            assertThat(calls.get()).isEqualTo(first + 1);
            mvc.perform(
                            json(
                                    put(BASE + "?revision=1"),
                                    admin,
                                    keep.replace("embedding-a", "embedding-b")))
                    .andExpect(status().isOk());
            int second = calls.get();
            assertThat(body(as(get(search), analyst))).contains("embedding-b");
            assertThat(calls.get()).isGreaterThan(second + 1);
            // 缺价时必须尊重管理员的回退授权，不能把预算拒绝当作普通网络异常。
            int beforeBudget = calls.get();
            var policy =
                    q(
                            "{'revision':0,'enabled':true,'monthlyLimit':10,'warnPercent':80,'inputLimit':65536,'outputLimit':500,'allowRules':false}");
            var budget = "/api/v1/diagnostics/budget";
            mvc.perform(json(put(budget), admin, policy)).andExpect(status().isOk());
            mvc.perform(as(get(search), analyst))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
            var fallback = policy.replace("false", "true").replace("revision\":0", "revision\":1");
            mvc.perform(json(put(budget), admin, fallback)).andExpect(status().isOk());
            mvc.perform(as(get(search), analyst))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.degraded").value(true));
            assertThat(calls.get()).isEqualTo(beforeBudget);
            var off = policy.replace("true", "false").replace("revision\":0", "revision\":2");
            mvc.perform(json(put(budget), admin, off)).andExpect(status().isOk());
            server.stop(0);
            mvc.perform(as(get(search), analyst)).andExpect(jsonPath("$.degraded").value(true));
            var disabled = new EmbeddingDraft(url, "embedding-b", 5, false, "", true);
            mvc.perform(json(put(BASE + "?revision=2"), admin, json.writeValueAsString(disabled)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.hasKey").value(false));
            mvc.perform(as(get(search), analyst)).andExpect(jsonPath("$.degraded").value(false));
            mvc.perform(as(delete(BASE + "?revision=3"), analyst))
                    .andExpect(status().isForbidden());
            mvc.perform(as(delete(BASE + "?revision=3"), admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.source").value("local"));
        } finally {
            server.stop(0);
        }
    }
}
