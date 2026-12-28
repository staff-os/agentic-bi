package io.staffos.query.exec;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.staffos.common.OperationContext;
import io.staffos.common.OperationContext.Outcome;
import io.staffos.common.OperationContext.Stage;
import java.util.Locale;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/** 查询请求、执行段和缓存决策独立计量。只允许固定标签，不将真实异常传给导出器。 */
public final class QueryMeasurements {
    public enum Path {
        EXECUTE,
        PAGE,
        SNAPSHOT,
        ALL_ROWS,
        ANALYSIS,
        VALUES
    }

    private final ObservationRegistry registry;

    public QueryMeasurements(ObservationRegistry registry) {
        this.registry = registry;
    }

    public <T> T request(Path path, Supplier<T> task) {
        return timed(new Timer(start("bi.query.request", "path", path), null), task);
    }

    /** 保留原有缓存流程中实际执行段的口径。 */
    public <T> T execution(Supplier<T> task) {
        return timed(new Timer(start("bi.query", null, null), null), task);
    }

    public <T extends @Nullable Object> T stage(Stage stage, Supplier<T> task) {
        return timed(begin(stage), task);
    }

    Timer begin(Stage stage) {
        return new Timer(start("bi.query.stage", "stage", stage), OperationContext.start(stage));
    }

    public enum Cache {
        HIT,
        MISS,
        ONLY_MISS,
        BYPASS,
        UNAVAILABLE
    }

    public record Lookup<T>(Cache status, T value) {}

    public <T> T cache(Supplier<Lookup<T>> lookup) {
        Timer timer = new Timer(start("bi.query.cache", null, null), null);
        try {
            Lookup<T> result = lookup.get();
            timer.finish(result.status().name().toLowerCase(Locale.ROOT));
            OperationContext.outcome(
                    switch (result.status()) {
                        case HIT -> Outcome.CACHE_HIT;
                        case MISS -> Outcome.CACHE_MISS;
                        case ONLY_MISS -> Outcome.CACHE_ONLY_MISS;
                        case BYPASS -> Outcome.CACHE_BYPASS;
                        case UNAVAILABLE -> Outcome.CACHE_UNAVAILABLE;
                    });
            return result.value();
        } catch (RuntimeException e) {
            timer.finish(OperationContext.failure(e));
            throw e;
        }
    }

    private Observation start(String name, @Nullable String key, @Nullable Enum<?> tag) {
        try {
            var observation = Observation.createNotStarted(name, registry);
            if (key != null && tag != null) {
                observation.lowCardinalityKeyValue(key, tag.name().toLowerCase(Locale.ROOT));
            }
            return observation.start();
        } catch (RuntimeException ignored) {
            // 采集端失效也要继续执行原请求。
            return Observation.NOOP;
        }
    }

    private static <T extends @Nullable Object> T timed(Timer timer, Supplier<T> task) {
        try {
            T value = task.get();
            timer.finish("ok");
            return value;
        } catch (RuntimeException e) {
            timer.finish(OperationContext.failure(e));
            throw e;
        }
    }

    /** JDBC 可能在拿到连接之前或之后异常退出，连接阶段只结束一次。 */
    static final class Timer {
        private final Observation observation;
        private final OperationContext.@Nullable Timing timing;
        private boolean stopped;

        Timer(Observation observation, OperationContext.@Nullable Timing timing) {
            this.observation = observation;
            this.timing = timing;
        }

        void finish(String result) {
            if (stopped) {
                return;
            }
            stopped = true;
            if (timing != null) {
                timing.finish(result);
            }
            try {
                observation.lowCardinalityKeyValue("result", result).stop();
            } catch (RuntimeException ignored) {
                // 观测失败不可覆盖查询结果、错误码或触发重复执行。
            }
        }
    }
}
