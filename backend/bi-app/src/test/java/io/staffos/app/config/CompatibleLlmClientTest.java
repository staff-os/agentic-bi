package io.staffos.app.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class CompatibleLlmClientTest {
    @Test
    void sendsChatMessagesAndHandlesFailure() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var body = new java.util.concurrent.atomic.AtomicReference<String>();
        server.createContext(
                "/v1/chat/completions",
                x -> {
                    try (x) {
                        if (!"Bearer local-test"
                                .equals(x.getRequestHeaders().getFirst("Authorization"))) {
                            x.sendResponseHeaders(401, -1);
                            return;
                        }
                        body.set(
                                new String(
                                        x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                        byte[] bytes =
                                "{\"choices\":[{\"message\":{\"content\":\"渠道\"}}]}"
                                        .getBytes(StandardCharsets.UTF_8);
                        x.sendResponseHeaders(200, bytes.length);
                        x.getResponseBody().write(bytes);
                    }
                });
        server.start();
        try {
            String root = "http://127.0.0.1:" + server.getAddress().getPort();
            var client = new CompatibleLlmClient(root + "/v1/", "test-model", "local-test", 5);
            assertThat(client.complete("系统", "问题")).isEqualTo("渠道");
            assertThat(body.get()).contains("系统", "问题", "test-model").doesNotContain("local-test");
            assertThat(body.get()).doesNotContain("chat_template_kwargs");
            new CompatibleLlmClient(root, "qwen3", "local-test", 5, true).complete("格式", "上周销售额");
            assertThat(body.get())
                    .contains(
                            "\"enable_thinking\":false",
                            "\"temperature\":0",
                            "\"max_tokens\":1024");
            new CompatibleLlmClient(root, "qwen3-30b-a3b", "local-test", 5, true)
                    .complete("格式", "月度收入");
            assertThat(body.get()).contains("\"enable_thinking\":false", "\"temperature\":0");
            assertThatThrownBy(() ->
                            new CompatibleLlmClient(root, "test-model", "", 5).complete("", ""))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            server.stop(0);
        }
    }
}
