package io.staffos.app.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.staffos.agent.event.EventType;
import io.staffos.common.OperationContext;
import io.staffos.common.OperationContext.Stage;
import io.staffos.common.Scope;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.json.JsonMapper;

class QuestionTraceTest {
    private static final String TRACE = "1234567890abcdef1234567890abcdef";
    private final Scope scope =
            new Scope("tenant-secret", "work", "user-private", Set.of(), Map.of(), 1);
    private final JsonMapper json = JsonMapper.builder().build();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final Diagnostics service =
            new Diagnostics(
                    JdbcClient.create(new DriverManagerDataSource("jdbc:h2:mem:trace")),
                    json,
                    meters,
                    30000,
                    90000,
                    7);

    @Test
    void optInOfflineAndFailureSampling() {
        var local = new TraceSink(meters, json, "", "", "0", "false", "false", "", "");
        assertThat(local.start("ASK", null)).isNull();
        local.stop();
        var sink =
                new TraceSink(
                        meters,
                        json,
                        "http://127.0.0.1:1/v1/traces",
                        "",
                        "0",
                        "false",
                        "false",
                        "",
                        "");
        try {
            var req = new MockHttpServletRequest();
            req.addHeader("traceparent", "00-" + TRACE + "-0123456789abcdef-01");
            var trace = sink.start("ASK", req);
            var normal = trace.key("COMPLETED", false, false);
            assertThat(normal.traceId()).isNotEqualTo(TRACE);
            assertThat(normal.sampled()).isFalse();
            assertThat(trace.header()).isNull();
            assertThat(trace.key("COMPLETED", true, false).sampled()).isTrue();
            assertThat(trace.key("FAILED", false, false).sampled()).isTrue();
            assertThat(trace.key("COMPLETED", false, true).sampled()).isTrue();
        } finally {
            sink.stop();
        }
    }

    @Test
    void shutdownAccountsForBothInFlightAndQueuedTraces() throws Exception {
        var received = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/traces",
                exchange -> {
                    try (exchange) {
                        exchange.getRequestBody().readAllBytes();
                        received.countDown();
                        release.await(8, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
        server.start();
        var sink =
                new TraceSink(
                        meters,
                        json,
                        "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/traces",
                        "",
                        "100",
                        "false",
                        "false",
                        "",
                        "");
        var key = new QuestionTrace.Key(TRACE, "0123456789abcdef", true);
        var spans =
                List.of(new QuestionTrace.Segment("fedcba9876543210", "", "bi.ASK", 1, 1, 2, "OK"));
        try {
            sink.send(key, spans);
            // 采集器收到请求但尚未响应，单线程写入器的第二次发送必然仍在排队。
            assertThat(received.await(5, TimeUnit.SECONDS)).isTrue();
            sink.send(key, spans);
            sink.stop();
            var dropped = meters.counter("bi.trace.dropped", "reason", "shutdown");
            await().timeout(5, TimeUnit.SECONDS)
                    .untilAsserted(() -> assertThat(dropped.count()).isEqualTo(2));
            assertThat(meters.counter("bi.trace.dropped", "reason", "transport").count()).isZero();
            assertThat(meters.counter("bi.trace.exported").count()).isZero();
        } finally {
            release.countDown();
            server.stop(0);
            sink.stop();
            service.close();
            meters.close();
        }
    }

    @Test
    void failuresCausedByShutdownAreNotCountedAsTransport() throws Exception {
        var sending = new CountDownLatch(1);
        // 关闭客户端引起的连接错误可能先于中断到达发送线程，这里固定这个先后顺序。
        var broken = mock(JsonMapper.class);
        when(broken.writeValueAsBytes(any()))
                .thenAnswer(call -> {
                    sending.countDown();
                    try {
                        new CountDownLatch(1).await();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException("连接已关闭", e);
                    }
                    return new byte[0];
                });
        var sink =
                new TraceSink(
                        meters,
                        broken,
                        "http://127.0.0.1:1/v1/traces",
                        "",
                        "100",
                        "false",
                        "false",
                        "",
                        "");
        sink.send(new QuestionTrace.Key(TRACE, "0123456789abcdef", true), List.of());
        assertThat(sending.await(5, TimeUnit.SECONDS)).isTrue();
        sink.stop();
        await().timeout(5, TimeUnit.SECONDS)
                .untilAsserted(() ->
                        assertThat(meters.counter("bi.trace.dropped", "reason", "shutdown").count())
                                .isOne());
        assertThat(meters.counter("bi.trace.dropped", "reason", "transport").count()).isZero();
    }

    @Test
    void parallelStagesCrossThreadAndCollectorOutageRemainIsolated() throws Exception {
        var rows = new LinkedBlockingQueue<String>();
        var status = new AtomicInteger(503);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/",
                exchange -> {
                    try (exchange) {
                        rows.add(
                                new String(
                                        exchange.getRequestBody().readAllBytes(),
                                        StandardCharsets.UTF_8));
                        exchange.sendResponseHeaders(status.get(), 2);
                        exchange.getResponseBody().write("{}".getBytes(StandardCharsets.UTF_8));
                    }
                });
        server.start();
        var sink =
                new TraceSink(
                        meters,
                        json,
                        "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/traces",
                        "127.0.0.1",
                        "100",
                        "true",
                        "true",
                        "r1",
                        "private test");
        service.tracing(sink);
        try {
            var req = new MockHttpServletRequest();
            req.setRemoteAddr("127.0.0.1");
            req.addHeader("traceparent", "00-" + TRACE + "-0123456789abcdef-01");
            var failed = sink.start("ASK", req);
            var op = new Operation(scope, "ASK", service, failed);
            // 采集器拒绝，仍然给业务返回原结果，且只记一次失败。
            var summary = op.prepare("sid-secret", EventType.TURN_DONE, Map.of());
            failed.close(summary);
            assertThat(rows.poll(8, TimeUnit.SECONDS)).isNotNull();
            for (int i = 0;
                    i < 200
                            && meters.counter("bi.trace.dropped", "reason", "transport").count()
                                    < 1;
                    i++) {
                Thread.sleep(25);
            }
            assertThat(meters.counter("bi.trace.dropped", "reason", "transport").count()).isOne();
            assertThat(summary.status()).isEqualTo("COMPLETED");
            status.set(200);
            var trace = sink.start("ASK", req);
            var active = new Operation(scope, "ASK", service, trace);
            String header;
            try (var workers = Executors.newVirtualThreadPerTaskExecutor();
                    var binding = OperationContext.bind(active)) {
                var plan = OperationContext.start(Stage.PLAN);
                var one =
                        workers.submit(
                                OperationContext.callable(() ->
                                        OperationContext.measure(
                                                Stage.NODE,
                                                () ->
                                                        OperationContext.measure(
                                                                Stage.MODEL,
                                                                () -> {
                                                                    var outbound =
                                                                            HttpRequest.newBuilder(
                                                                                    URI.create(
                                                                                            "https://sensitive.example"));
                                                                    OperationContext.inject(
                                                                            outbound);
                                                                    return outbound.build()
                                                                            .headers()
                                                                            .firstValue(
                                                                                    "traceparent")
                                                                            .orElseThrow();
                                                                }))));
                var two =
                        workers.submit(
                                OperationContext.callable(
                                        () -> OperationContext.measure(Stage.NODE, () -> 42)));
                header = one.get(3, TimeUnit.SECONDS);
                assertThat(two.get(3, TimeUnit.SECONDS)).isEqualTo(42);
                plan.finish("ok");
                var terminal =
                        service.prepare(
                                "sid-secret",
                                EventType.TURN_DONE,
                                Map.of("text", "private question"));
                assertThat(terminal.encoded()).contains(TRACE).doesNotContain("private question");
                trace.close(json.readValue(terminal.encoded(), Operation.Snapshot.class));
            }
            assertThat(OperationContext.current()).isNull();
            var spans = rows.poll(5, TimeUnit.SECONDS);
            var logs = rows.poll(5, TimeUnit.SECONDS);
            assertThat(spans)
                    .contains(
                            "resourceSpans",
                            TRACE,
                            "bi.ASK",
                            "bi.PLAN",
                            "bi.MODEL",
                            "0123456789abcdef");
            assertThat(logs).contains("resourceLogs", TRACE, "bi.NODE");
            assertThat(spans + logs)
                    .doesNotContain(
                            "sid-secret",
                            "user-private",
                            "tenant-secret",
                            "sensitive",
                            "private",
                            "http",
                            "0123456789abcdef-01");
            var tree = json.readTree(spans).at("/resourceSpans/0/scopeSpans/0/spans");
            var plan =
                    tree.valueStream()
                            .filter(s -> s.path("name").asString().equals("bi.PLAN"))
                            .findFirst()
                            .orElseThrow();
            var nodes =
                    tree.valueStream()
                            .filter(s -> s.path("name").asString().equals("bi.NODE"))
                            .toList();
            assertThat(nodes)
                    .hasSize(2)
                    .allMatch(n -> n.path("parentSpanId").equals(plan.path("spanId")));
            assertThat(nodes.get(0).path("spanId")).isNotEqualTo(nodes.get(1).path("spanId"));
            var child =
                    tree.valueStream()
                            .filter(s -> s.path("name").asString().equals("bi.MODEL"))
                            .findFirst()
                            .orElseThrow();
            assertThat(header)
                    .isEqualTo("00-" + TRACE + "-" + child.path("spanId").asString() + "-01");
            assertThat(nodes.stream().map(n -> n.path("spanId")))
                    .contains(child.path("parentSpanId"));
        } finally {
            server.stop(0);
            sink.stop();
            service.close();
            meters.close();
        }
    }
}
