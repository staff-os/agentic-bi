package io.staffos.app.intelligence;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 下游地址来自服务端配置或管理员审核的模型连接，错误响应不透传给调用者。 */
final class JsonPost {
    private static final HttpClient CLIENT =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private JsonPost() {}

    static JsonNode send(String endpoint, String authorization, Object body) {
        return send(endpoint, authorization, body, 10);
    }

    static JsonNode send(String endpoint, String authorization, Object body, int timeoutSeconds) {
        var req =
                HttpRequest.newBuilder(URI.create(endpoint))
                        .timeout(Duration.ofSeconds(timeoutSeconds))
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        // 部分明文接口会拒绝 h2c 升级头。HTTPS 仍沿用客户端的协议协商。
        if ("http".equalsIgnoreCase(URI.create(endpoint).getScheme())) {
            req.version(HttpClient.Version.HTTP_1_1);
        }
        if (!authorization.isBlank()) {
            req.header("Authorization", authorization);
        }
        io.staffos.common.OperationContext.inject(req);
        try {
            var res = CLIENT.send(req.build(), HttpResponse.BodyHandlers.ofByteArray());
            if (res.statusCode() / 100 != 2 || res.body().length > 16777216) {
                if (res.statusCode() == 429) {
                    io.staffos.agent.nlq.ModelCallTrace.note(
                            io.staffos.agent.nlq.ModelCallTrace.Result.LIMITED);
                }
                throw new IllegalStateException("下游接口响应异常");
            }
            try {
                return JSON.readTree(res.body());
            } catch (RuntimeException invalid) {
                io.staffos.agent.nlq.ModelCallTrace.note(
                        io.staffos.agent.nlq.ModelCallTrace.Result.INVALID);
                throw invalid;
            }
        } catch (IOException ex) {
            throw new IllegalStateException("下游连接失败", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("请求中断", ex);
        }
    }
}
