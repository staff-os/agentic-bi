package io.staffos.app.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.longThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.common.OperationContext;
import io.staffos.common.OperationContext.Stage;
import io.staffos.query.QueryService;
import io.staffos.query.demo.DemoModel;
import java.net.InetSocketAddress;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

class ModelUsageFailureTest {
    @Test
    void loopbackModelTimeoutIsReportedByTheParserWithoutRequestOrErrorText() throws Exception {
        var requests = new AtomicInteger();
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/chat/completions",
                exchange -> {
                    try (exchange) {
                        requests.incrementAndGet();
                        // 接收后不返回，直到客户端自己的超时生效。
                        release.await(15, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                });
        server.start();
        try {
            var client =
                    new CompatibleLlmClient(
                            "http://127.0.0.1:" + server.getAddress().getPort(), "slow", "", 2);
            var parser =
                    new LlmQuestionParser(
                            client,
                            mock(QueryService.class),
                            new RuleBasedQuestionParser(() -> LocalDate.of(2026, 12, 15)));
            var listener = mock(OperationContext.Listener.class);
            try (var binding = OperationContext.bind(listener)) {
                assertThatThrownBy(() -> parser.classify("测试输入", DemoModel.steward("sam"), "slow"))
                        .isInstanceOf(IllegalStateException.class)
                        .hasCauseInstanceOf(HttpTimeoutException.class);
            }
            assertThat(requests).hasValue(1);
            verify(listener).started(Stage.MODEL);
            verify(listener).begin(Stage.MODEL, null);
            verify(listener).traceparent();
            verify(listener).finished(eq(Stage.MODEL), longThat(nanos -> nanos > 0), eq("timeout"));
            org.mockito.Mockito.verifyNoMoreInteractions(listener);
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test
    void absentUsageTableCanNeitherInvalidateAReplyNorReplaceTheOriginalFailure() throws Exception {
        var data = new JdbcDataSource();
        data.setURL("jdbc:h2:mem:missing_usage");
        var registry = new SimpleMeterRegistry();
        var catalog =
                new ModelCatalog(
                        JdbcClient.create(data),
                        JsonMapper.builder().build(),
                        new DataSourceProperties(
                                java.util.Base64.getEncoder().encodeToString(new byte[32]),
                                true,
                                List.of(),
                                true,
                                false,
                                1,
                                1),
                        new PlatformProperties(
                                "Asia/Shanghai", 1, List.of(), null, Map.of(), null, null, null),
                        registry,
                        false);
        var requests = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/chat/completions",
                exchange -> {
                    try (exchange) {
                        if (requests.incrementAndGet() == 1) {
                            byte[] body =
                                    """
                                    {"choices":[{"message":{"content":"结果保留"}}]}
                                    """
                                            .getBytes(StandardCharsets.UTF_8);
                            exchange.sendResponseHeaders(200, body.length);
                            exchange.getResponseBody().write(body);
                        } else {
                            exchange.sendResponseHeaders(503, -1);
                        }
                    }
                });
        server.start();
        try {
            var model =
                    new ModelCatalog.Entry(
                            "m",
                            "测试",
                            "Custom",
                            "http://127.0.0.1:" + server.getAddress().getPort(),
                            "test",
                            5,
                            true,
                            "");
            var client = catalog.measured("t1", model);
            assertThat(client.complete("系统", "问题")).isEqualTo("结果保留");
            assertThatThrownBy(() -> client.complete("系统", "第二次")).hasMessage("模型请求失败 503");
            assertThat(requests).hasValue(2);
            assertThat(registry.get("bi.model.usage.dropped").counter().count()).isEqualTo(2);
        } finally {
            server.stop(0);
            registry.close();
        }
    }
}
