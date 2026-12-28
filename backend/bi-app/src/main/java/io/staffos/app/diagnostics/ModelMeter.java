package io.staffos.app.diagnostics;

import io.micrometer.core.instrument.MeterRegistry;
import io.staffos.agent.nlq.ModelCallTrace;
import io.staffos.common.Hashing;
import io.staffos.common.OperationContext;
import jakarta.annotation.PreDestroy;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/** 区分接口调用和模型输出是否可用。每次尝试只生成一条计量，不重试业务。 */
@Service
public final class ModelMeter {
    public enum Purpose {
        QUERY,
        ANALYSIS,
        CLASSIFY,
        TABLE,
        EMBEDDING,
        TEST
    }

    public enum Origin {
        TENANT,
        DEPLOYMENT,
        VECTOR,
        VECTOR_DEFAULT,
        CHAT_TEST,
        VECTOR_TEST
    }

    /** 版本按租户、来源、部署地址和配置模型名区分，不持有原始地址或凭据。 */
    public record Target(String tenant, Origin origin, String key) {
        public static Target of(
                String tenant, Origin origin, String providerId, String endpoint, String model) {
            // 前段随配置变化，后段标识同一租户的同一个模型。两段均不含凭据。
            String family = Hashing.sha256(String.join("\n", tenant, origin.name(), providerId));
            String version = Hashing.sha256(String.join("\n", family, endpoint, model));
            return new Target(tenant, origin, version.substring(0, 40) + family.substring(0, 24));
        }

        public static String family(String key) {
            return key.substring(40);
        }

        public static Target probe(String tenant, Origin origin) {
            return of(tenant, origin, "", "", "");
        }
    }

    private final JdbcClient db;
    private final MeterRegistry meters;
    private final int days;
    private final ModelBudget budget;
    private final ThreadPoolExecutor writer =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(1024),
                    Thread.ofPlatform().daemon().name("bi-model-meter").factory());

    public ModelMeter(
            JdbcClient db,
            MeterRegistry meters,
            ModelBudget budget,
            @Value("${bi.diagnostics.retention-days:7}") int days) {
        this.db = db;
        this.meters = meters;
        this.budget = budget;
        this.days = Math.clamp(days, 1, 90);
    }

    @PreDestroy
    void shutdown() {
        writer.shutdown();
    }

    /** 用量缺失、分项不一致及非整数均不推定。向量接口只有输入。 */
    public static void tokens(JsonNode root, boolean vector) {
        var usage = root.path("usage");
        long input = count(usage.path("prompt_tokens"));
        long output = vector ? 0 : count(usage.path("completion_tokens"));
        long total = count(usage.path("total_tokens"));
        if (input >= 0 && output >= 0) {
            if (usage.has("total_tokens") && total != input + output) {
                ModelCallTrace.usage(-1, -1, -1);
                return;
            }
            total = input + output;
        }
        ModelCallTrace.usage(input, output, total);
    }

    private static long count(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToLong()) {
            return -1;
        }
        long n = value.asLong();
        return n >= 0 && n <= Integer.MAX_VALUE ? n : -1;
    }

    public <T> T observe(
            Target target,
            Purpose purpose,
            boolean backup,
            Supplier<T> request,
            Predicate<T> fallback) {
        try (var trace = new ModelCallTrace(size -> budget.reserve(target, purpose, size))) {
            boolean usedFallback = false;
            try {
                T result = request.get();
                trace.check();
                usedFallback = fallback.test(result);
                return result;
            } finally {
                var attempts = trace.attempts();
                if (!attempts.isEmpty()) {
                    String op =
                            purpose == Purpose.TEST
                                    ? null
                                    : OperationContext.current() == null
                                            ? null
                                            : OperationContext.current().id();
                    boolean degraded = usedFallback;
                    enqueue(() -> record(target, purpose, backup, attempts, degraded, op));
                }
            }
        }
    }

    public <T> T direct(Target target, Purpose purpose, Supplier<T> request) {
        return observe(
                target, purpose, false, () -> ModelCallTrace.measure(request), ignored -> false);
    }

    private void record(
            Target target,
            Purpose purpose,
            boolean backup,
            List<ModelCallTrace.Attempt> attempts,
            boolean degraded,
            @Nullable String operation) {
        String session = null;
        if (operation != null) {
            session =
                    db.sql(
                                    """
                                    SELECT e.session_id FROM session_event e JOIN chat_session c ON c.id=e.session_id
                                    WHERE c.tenant=? AND e.operation_id=? LIMIT 1
                                    """)
                            .params(target.tenant(), operation)
                            .query(String.class)
                            .optional()
                            .orElse(null);
            // 提交前会话已删除时不能复建诊断关联。
            if (session == null) {
                dropped();
                return;
            }
        }
        for (int i = 0; i < attempts.size(); i++) {
            var attempt = attempts.get(i);
            db.sql(
                            """
                            INSERT INTO model_attempt(id,tenant,version_key,origin,purpose,called_at,elapsed_ms,
                                outcome,retried,fallback,backup,input_tokens,output_tokens,total_tokens,session_id,operation_id)
                            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                            """)
                    .params(
                            UUID.randomUUID().toString(),
                            target.tenant(),
                            target.key(),
                            target.origin().name(),
                            purpose.name(),
                            Timestamp.from(attempt.at),
                            attempt.millis,
                            attempt.result.name(),
                            i > 0,
                            degraded && i == attempts.size() - 1,
                            backup,
                            attempt.input,
                            attempt.output,
                            attempt.total,
                            session,
                            operation)
                    .update();
        }
    }

    private void dropped() {
        try {
            meters.counter("bi.telemetry.dropped").increment();
        } catch (RuntimeException ignored) {
            // 观测端同时失效也不能影响问数。
        }
    }

    private void enqueue(Runnable action) {
        try {
            writer.execute(() -> {
                try {
                    action.run();
                } catch (RuntimeException unavailable) {
                    dropped();
                }
            });
        } catch (RuntimeException unavailable) {
            dropped();
        }
    }

    public int retention() {
        return days;
    }

    @Scheduled(fixedDelayString = "PT1H")
    public void cleanup() {
        enqueue(() ->
                db.sql("DELETE FROM model_attempt WHERE called_at<?")
                        .param(Timestamp.from(Instant.now().minus(Duration.ofDays(days))))
                        .update());
    }
}
