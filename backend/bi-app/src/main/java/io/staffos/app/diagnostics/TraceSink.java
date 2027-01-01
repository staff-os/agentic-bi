package io.staffos.app.diagnostics;

import io.micrometer.core.instrument.MeterRegistry;
import io.staffos.app.diagnostics.QuestionTrace.Key;
import io.staffos.app.diagnostics.QuestionTrace.Segment;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 独立、限量的 OTLP/HTTP JSON 输出。业务请求和摘要写入线程都不等待网络。 */
@Component
final class TraceSink {
    private final MeterRegistry meters;
    private final JsonMapper json;
    private final @Nullable URI endpoint;
    private final String gateway;
    private final boolean logs;
    private final List<Object> attributes = new ArrayList<>();
    private final String instance = QuestionTrace.id(8);
    private final ThreadPoolExecutor writer =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(256),
                    Thread.ofPlatform().daemon().name("bi-otlp").factory());
    private @Nullable HttpClient client;
    final int percent;
    final boolean propagate;

    TraceSink(
            MeterRegistry meters,
            JsonMapper json,
            @Value("${BI_TRACE_ENDPOINT:}") String target,
            @Value("${BI_TRACE_GATEWAY:}") String gateway,
            @Value("${BI_TRACE_SAMPLE_PERCENT:10}") String percent,
            @Value("${BI_TRACE_PROPAGATE:false}") String propagate,
            @Value("${BI_TRACE_LOGS:false}") String logs,
            @Value("${BI_RELEASE_ID:}") String release,
            @Value("${BI_TRACE_ENVIRONMENT:}") String environment) {
        this.meters = meters;
        this.json = json;
        this.gateway = gateway;
        this.propagate = Boolean.parseBoolean(propagate);
        this.logs = Boolean.parseBoolean(logs);
        this.percent =
                percent.matches("[0-9]{1,3}") ? Math.min(100, Integer.parseInt(percent)) : 10;
        this.endpoint = parse(target);
        attributes.add(attr("service.name", "bi-platform"));
        attributes.add(attr("service.instance.id", instance));
        if (release.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,62}")) {
            attributes.add(attr("service.version", release));
        }
        if (environment.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,31}")) {
            attributes.add(attr("deployment.environment.name", environment));
        }
        safe(() -> {
            meters.gauge("bi.trace.queue", writer, w -> w.getQueue().size());
            meters.counter("bi.trace.dropped", "reason", "transport");
            if (endpoint == null && !target.isBlank()) {
                loss("config");
            }
        });
    }

    private static @Nullable URI parse(String target) {
        try {
            URI uri = URI.create(target);
            if (uri.getHost() != null
                    && uri.getUserInfo() == null
                    && uri.getQuery() == null
                    && uri.getFragment() == null
                    && Set.of("http", "https").contains(uri.getScheme())
                    && uri.getPath().endsWith("/v1/traces")) {
                return uri;
            }
        } catch (IllegalArgumentException ignored) {
            /* 配置错误只停止追踪。 */
        }
        return null;
    }

    @Nullable QuestionTrace start(String entry, @Nullable HttpServletRequest request) {
        if (endpoint == null) {
            return null;
        }
        try {
            String parent = null;
            if (!gateway.isEmpty() && request != null && gateway.equals(request.getRemoteAddr())) {
                var headers = request.getHeaders("traceparent");
                if (headers.hasMoreElements()) {
                    parent = headers.nextElement();
                }
                if (headers.hasMoreElements()) {
                    parent = null;
                }
            }
            return new QuestionTrace(this, entry, parent);
        } catch (RuntimeException ignored) {
            loss("context");
            return null;
        }
    }

    void safe(Runnable task) {
        try {
            task.run();
        } catch (RuntimeException ignored) {
            /* 采集器与指标同时失效时也不得影响业务。 */
        }
    }

    void loss(String reason) {
        safe(() -> {
            meters.counter("bi.trace.dropped", "reason", reason).increment();
            meters.counter("bi.telemetry.dropped").increment();
        });
    }

    boolean enabled() {
        return endpoint != null;
    }

    void delivery(Operation.Snapshot snapshot, String stage, Instant start, Instant end) {
        var trace = snapshot.facts() == null ? null : snapshot.facts().trace();
        if (trace == null || !trace.valid() || !trace.sampled()) {
            return;
        }
        long first = QuestionTrace.epoch(start);
        String state = "DISPLAY_FAILED".equals(stage) ? "ERROR" : "OK";
        send(
                trace,
                List.of(
                        new Segment(
                                QuestionTrace.id(8),
                                trace.rootSpanId(),
                                "bi." + stage,
                                1,
                                first,
                                Math.max(first + 1, QuestionTrace.epoch(end)),
                                state)));
    }

    void send(Key key, List<Segment> parts) {
        if (endpoint == null) {
            return;
        }
        if (!key.sampled()) {
            safe(() -> meters.counter("bi.trace.excluded").increment());
            return;
        }
        try {
            writer.execute(() -> {
                try {
                    var rows = parts.stream().map(s -> span(key, s)).toList();
                    post(endpoint, envelope("Spans", "spans", rows));
                    if (logs) {
                        var messages = parts.stream().map(s -> log(key, s)).toList();
                        post(endpoint.resolve("logs"), envelope("Logs", "logRecords", messages));
                    }
                    safe(() -> meters.counter("bi.trace.exported").increment());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    loss("shutdown");
                } catch (IOException | RuntimeException ignored) {
                    // 停止时关闭客户端引起的连接错误可能先于中断到达，仍属于停止造成的丢弃。
                    loss(writer.isShutdown() ? "shutdown" : "transport");
                }
            });
        } catch (RuntimeException unavailable) {
            loss("queue");
        }
    }

    private void post(URI target, Object value) throws IOException, InterruptedException {
        if (client == null) {
            client =
                    HttpClient.newBuilder()
                            .connectTimeout(Duration.ofSeconds(1))
                            .version(HttpClient.Version.HTTP_1_1)
                            .followRedirects(HttpClient.Redirect.NEVER)
                            .build();
        }
        var req =
                HttpRequest.newBuilder(target)
                        .timeout(Duration.ofSeconds(2))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(value)))
                        .build();
        // 分块限制采集器响应。错误网关返回超大页面时，不能先复制整份内容到堆中。
        var bytes = new ByteArrayOutputStream();
        var response =
                client.send(
                        req,
                        HttpResponse.BodyHandlers.ofByteArrayConsumer(chunk ->
                                chunk.ifPresent(data -> {
                                    if (data.length > 8192 - bytes.size()) {
                                        throw new IllegalStateException("采集器响应过大");
                                    }
                                    bytes.writeBytes(data);
                                })));
        if (response.statusCode() != 200 || bytes.size() == 0) {
            throw new IOException("观测数据未被接收");
        }
        var body = json.readTree(bytes.toByteArray());
        if (!body.isObject()) {
            throw new IOException("采集器响应格式错误");
        }
        var partial = body.path("partialSuccess");
        if (partial.path("rejectedSpans").asLong(0) > 0
                || partial.path("rejectedLogRecords").asLong(0) > 0) {
            loss("partial");
        }
    }

    private Map<String, Object> envelope(String type, String field, Object rows) {
        var scope = Map.of("scope", Map.of("name", "io.staffos.question"), field, rows);
        var resource =
                Map.of(
                        "resource",
                        Map.of("attributes", attributes),
                        "scope" + type,
                        List.of(scope));
        return Map.of("resource" + type, List.of(resource));
    }

    private static Map<String, Object> attr(String key, String value) {
        return Map.of("key", key, "value", Map.of("stringValue", value));
    }

    private static boolean error(Segment s) {
        return Set.of("ERROR", "FAILED", "TIMEOUT", "REJECTED").contains(s.result());
    }

    private static Map<String, Object> span(Key key, Segment s) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("traceId", key.traceId());
        value.put("spanId", s.id());
        if (!s.parent().isEmpty()) {
            value.put("parentSpanId", s.parent());
        }
        value.put("name", s.name());
        value.put("kind", s.kind());
        value.put("flags", 1);
        value.put("startTimeUnixNano", Long.toString(s.start()));
        value.put("endTimeUnixNano", Long.toString(s.end()));
        value.put("attributes", List.of(attr("bi.result", s.result())));
        value.put("status", Map.of("code", error(s) ? 2 : 0));
        return value;
    }

    private static Map<String, Object> log(Key key, Segment s) {
        return Map.of(
                "traceId",
                key.traceId(),
                "spanId",
                s.id(),
                "flags",
                1,
                "timeUnixNano",
                Long.toString(s.end()),
                "severityNumber",
                error(s) ? 17 : 9,
                "body",
                Map.of("stringValue", s.name()),
                "attributes",
                List.of(
                        attr("bi.result", s.result()),
                        attr("bi.elapsed_ns", Long.toString(s.end() - s.start()))));
    }

    @PreDestroy
    void stop() {
        int lost = writer.shutdownNow().size();
        if (lost > 0) {
            safe(() -> meters.counter("bi.trace.dropped", "reason", "shutdown").increment(lost));
        }
        if (client != null) {
            client.shutdownNow();
        }
    }
}
