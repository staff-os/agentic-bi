package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

class PhaseFourApiTest extends ApiTestSupport {
    private static HttpServer endpoint;
    private static final AtomicInteger AMOUNT = new AtomicInteger(17);

    @DynamicPropertySource
    static void localSources(DynamicPropertyRegistry config) throws IOException {
        config.add(
                "spring.datasource.url",
                () ->
                        "jdbc:h2:mem:phase4;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint.createContext(
                "/",
                exchange -> {
                    try (exchange) {
                        var data =
                                ("[{\"amount\":" + AMOUNT.get() + "}]")
                                        .getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, data.length);
                        exchange.getResponseBody().write(data);
                    }
                });
        endpoint.start();
        String url = "http://127.0.0.1:" + endpoint.getAddress().getPort() + "/";
        for (int i = 1; i <= 2; i++) {
            String id = "t" + i;
            String key = "bi.enterprise.sources[" + (i - 1) + "].";
            config.add(key + "tenant", () -> id);
            config.add(key + "key", () -> "demo_" + id);
            config.add(key + "name", () -> "订单" + id);
            config.add(key + "type", () -> "API");
            config.add(key + "url", () -> url);
            config.add(key + "password", () -> "ephemeral");
        }
    }

    @AfterAll
    static void cleanup() {
        if (endpoint != null) {
            endpoint.stop(0);
        }
    }

    @Test
    void pullAndRefreshAreScopedAndVersioned() throws Exception {
        String steward = token("sam");
        String base = "/api/v1/datasources";
        String path = base + "/demo_t1/snapshot?version=";
        String types = body(as(get(base + "/types"), steward));
        assertThat(types).contains("demo_t1").doesNotContain("demo_t2", "127.0.0.1", "ephemeral");
        mvc.perform(as(post(path + "0"), token("alice"))).andExpect(status().isForbidden());
        mvc.perform(as(post(base + "/demo_t2/snapshot?version=0"), steward))
                .andExpect(status().isBadRequest());
        assertThat(body(as(post(path + "0"), steward))).contains("REST API 外部快照");
        assertThat(body(as(get(base + "?type=API"), steward))).contains("demo_t1");
        assertThat(body(as(get(base + "?type=FILE"), steward))).doesNotContain("demo_t1");
        String preview = base + "/demo_t1/preview?schema=public&name=uploaded_data";
        assertThat(body(as(get(preview), steward))).contains("17");
        AMOUNT.set(38);
        body(as(post(path + "1"), steward));
        mvc.perform(as(post(path + "1"), steward)).andExpect(status().isConflict());
        assertThat(body(as(get(preview), steward))).contains("38");
    }
}
