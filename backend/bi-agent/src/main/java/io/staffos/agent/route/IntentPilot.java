package io.staffos.agent.route;

import io.staffos.agent.nlq.NluPredictor;
import io.staffos.agent.nlq.NluPredictor.Language;
import io.staffos.agent.nlq.NluPredictor.Prediction;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

/** 本地分类试点。影子任务只有聚合统计出口，不持有会话或数据访问对象。 */
public final class IntentPilot implements AutoCloseable {
    public enum Mode {
        OFF,
        SHADOW,
        SUGGEST
    }

    public enum Status {
        ACCEPTED,
        ABSTAIN,
        TIMEOUT,
        BUSY,
        FAILED,
        INVALID,
        TOO_LONG
    }

    public record Observation(
            Mode mode,
            Language language,
            Status status,
            Intent predicted,
            Intent original,
            long nanos) {}

    @FunctionalInterface
    public interface Observer {
        void record(Observation event);
    }

    private final Mode mode;
    private final Set<String> tenants;
    private final Set<Language> languages;
    private final NluPredictor predictor;
    private final String version;
    private final long budget;
    private final ThreadPoolExecutor workers;
    private final Observer observer;

    public IntentPilot(
            Mode mode,
            Set<String> tenants,
            Set<Language> languages,
            NluPredictor predictor,
            String version,
            int timeoutMs,
            int parallelism,
            Observer observer) {
        if (timeoutMs < 1
                || timeoutMs > 250
                || parallelism < 1
                || parallelism > 16
                || version.isBlank()) {
            throw new IllegalArgumentException("意图分类超时、并发或版本无效");
        }
        this.mode = mode;
        this.tenants = Set.copyOf(tenants);
        this.languages = Set.copyOf(languages);
        this.predictor = predictor;
        this.version = version;
        this.observer = observer;
        this.budget = TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        workers =
                new ThreadPoolExecutor(
                        0,
                        parallelism,
                        30,
                        TimeUnit.SECONDS,
                        new SynchronousQueue<>(),
                        Thread.ofPlatform()
                                .daemon(true)
                                .inheritInheritableThreadLocals(false)
                                .name("bi-intent-", 0)
                                .factory());
    }

    public boolean enabled(String tenant) {
        return mode != Mode.OFF && tenants.contains(tenant);
    }

    /** 前置判定只能返回非取数答复，空值表示保持原分流。 */
    public IntentPolicy.@Nullable Reply suggest(
            String text, IntentRouter router, BooleanSupplier verified, boolean choice) {
        if (mode != Mode.SUGGEST) {
            return null;
        }
        var language = IntentPolicy.language(text);
        if (!languages.contains(language) || language == Language.UNKNOWN) {
            return null;
        }
        return IntentPolicy.decide(
                text,
                language,
                router,
                () -> predict(text, language, router.route(text)),
                verified,
                choice);
    }

    public void shadow(String text, Intent original) {
        if (mode != Mode.SHADOW) {
            return;
        }
        var language = IntentPolicy.language(text);
        if (!languages.contains(language) || language == Language.UNKNOWN) {
            return;
        }
        long start = System.nanoTime();
        if (text.length() > 512) {
            observe(language, Status.TOO_LONG, Intent.UNKNOWN, original, start);
            return;
        }
        try {
            CompletableFuture.supplyAsync(() -> infer(text, language, start), workers)
                    .orTimeout(budget, TimeUnit.NANOSECONDS)
                    .whenComplete((result, error) -> {
                        if (error != null) {
                            observe(
                                    language,
                                    error instanceof TimeoutException
                                            ? Status.TIMEOUT
                                            : Status.FAILED,
                                    Intent.UNKNOWN,
                                    original,
                                    start);
                        } else {
                            assess(result, language, original, start);
                        }
                    });
        } catch (RejectedExecutionException busy) {
            observe(language, Status.BUSY, Intent.UNKNOWN, original, start);
        }
    }

    private Prediction infer(String text, Language language, long start) {
        return predictor.predict(text, language, start + budget);
    }

    private Intent predict(String text, Language language, Intent original) {
        long start = System.nanoTime();
        if (text.length() > 512) {
            return observe(language, Status.TOO_LONG, Intent.UNKNOWN, original, start);
        }
        try {
            var task = workers.submit(() -> infer(text, language, start));
            try {
                var result =
                        task.get(
                                Math.max(0, budget - (System.nanoTime() - start)),
                                TimeUnit.NANOSECONDS);
                return assess(result, language, original, start);
            } catch (TimeoutException late) {
                task.cancel(true);
                return observe(language, Status.TIMEOUT, Intent.UNKNOWN, original, start);
            } catch (InterruptedException interrupted) {
                task.cancel(true);
                Thread.currentThread().interrupt();
                return observe(language, Status.FAILED, Intent.UNKNOWN, original, start);
            }
        } catch (RejectedExecutionException busy) {
            return observe(language, Status.BUSY, Intent.UNKNOWN, original, start);
        } catch (ExecutionException failed) {
            return observe(language, Status.FAILED, Intent.UNKNOWN, original, start);
        }
    }

    private Intent assess(
            @Nullable Prediction result, Language language, Intent original, long start) {
        if (System.nanoTime() - start >= budget) {
            return observe(language, Status.TIMEOUT, Intent.UNKNOWN, original, start);
        }
        if (result == null || !version.equals(result.version())) {
            return observe(language, Status.INVALID, Intent.UNKNOWN, original, start);
        }
        return observe(
                language,
                result.confident() ? Status.ACCEPTED : Status.ABSTAIN,
                result.best(),
                original,
                start);
    }

    private Intent observe(
            Language language, Status status, Intent predicted, Intent original, long start) {
        try {
            observer.record(
                    new Observation(
                            mode,
                            language,
                            status,
                            predicted,
                            original,
                            System.nanoTime() - start));
        } catch (RuntimeException ignored) {
            // 观测异常不能触发重新派发或改变当前回答。
        }
        return status == Status.ACCEPTED ? predicted : Intent.UNKNOWN;
    }

    @Override
    public void close() {
        workers.shutdownNow();
    }
}
