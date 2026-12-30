package io.staffos.app.config;

import io.staffos.agent.nlq.LlmClient;
import io.staffos.agent.nlq.ModelCallTrace;
import io.staffos.agent.nlq.ModelCallTrace.Result;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/** 兼容 Chat Completions 接口，密钥只从服务端部署配置读取。 */
final class CompatibleLlmClient implements LlmClient {
    private static final HttpClient CLIENT =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final URI endpoint;
    private final String model;
    private final String key;
    private final Duration timeout;
    private final boolean fastQwen;

    CompatibleLlmClient(String base, String model, String key, int seconds) {
        this(base, model, key, seconds, false);
    }

    CompatibleLlmClient(String base, String model, String key, int seconds, boolean fastQwen) {
        this.fastQwen =
                fastQwen
                        && ("qwen3".equalsIgnoreCase(model)
                                || "qwen3-30b-a3b".equalsIgnoreCase(model));
        String url = base.strip().replaceAll("/+$", "");
        endpoint =
                URI.create(
                        url.endsWith("/chat/completions")
                                ? url
                                : url + (url.endsWith("/v1") ? "" : "/v1") + "/chat/completions");
        if (endpoint.getHost() == null
                || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null
                || endpoint.getFragment() != null
                || !List.of("http", "https").contains(endpoint.getScheme())
                || model.isBlank()
                || seconds < 1
                || seconds > 120) {
            throw new IllegalArgumentException("请检查模型地址、名称和超时（1–120 秒）");
        }
        this.model = model;
        this.key = key;
        timeout = Duration.ofSeconds(seconds);
    }

    @Override
    public String complete(String system, String user) {
        return chat(system, user).content();
    }

    record Reply(String content, long tokens) {}

    Reply chat(String system, String user) {
        Map<String, Object> body =
                new java.util.LinkedHashMap<>(
                        Map.of(
                                "model",
                                model,
                                "stream",
                                false,
                                "messages",
                                List.of(
                                        Map.of("role", "system", "content", system),
                                        Map.of("role", "user", "content", user))));
        // 仅在已确认支持模板参数的 Qwen3 服务上启用，避免影响其他兼容接口。
        int maximum = ModelCallTrace.authorize(JSON.writeValueAsBytes(body).length);
        if (maximum > 0) {
            body.put("max_tokens", maximum);
        }
        if (fastQwen) {
            body.put("chat_template_kwargs", Map.of("enable_thinking", false));
            body.put("temperature", 0);
            body.put("max_tokens", maximum > 0 ? Math.min(maximum, 1024) : 1024);
        }
        var req =
                HttpRequest.newBuilder(endpoint)
                        .timeout(timeout)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        if (!key.isBlank()) {
            req.header("Authorization", "Bearer " + key);
        }
        io.staffos.common.OperationContext.inject(req);
        try {
            var res =
                    CLIENT.send(
                            req.build(),
                            HttpResponse.BodyHandlers.ofString(
                                    java.nio.charset.StandardCharsets.UTF_8));
            if (res.statusCode() != 200) {
                if (res.statusCode() == 429) {
                    ModelCallTrace.note(Result.LIMITED);
                }
                throw new IllegalStateException("模型请求失败 " + res.statusCode());
            }
            tools.jackson.databind.JsonNode root;
            try {
                root = JSON.readTree(res.body());
            } catch (RuntimeException ex) {
                ModelCallTrace.note(Result.INVALID);
                throw ex;
            }
            io.staffos.app.diagnostics.ModelMeter.tokens(root, false);
            String content = root.at("/choices/0/message/content").asString("");
            if (content.isBlank() || !root.at("/choices/0/message/content").isString()) {
                ModelCallTrace.note(Result.INVALID);
                throw new IllegalStateException("模型未返回有效内容");
            }
            return new Reply(content, root.at("/usage/total_tokens").asLong(-1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("模型调用中断", e);
        } catch (IOException e) {
            throw new IllegalStateException("模型连接失败", e);
        }
    }
}
