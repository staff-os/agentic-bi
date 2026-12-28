package io.staffos.common;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.sql.SQLTimeoutException;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/** 只传递操作诊断观察器，不携带权限身份或业务内容。 */
public final class OperationContext {
    private record Frame(Listener listener, @Nullable Span span) {}

    private static final ThreadLocal<Frame> CURRENT = new ThreadLocal<>();

    /** 只传递父段引用。线程切换时不复制可变的阶段栈或安全上下文。 */
    public interface Span {
        @Nullable String header();

        void end(String result);
    }

    public enum Stage {
        ROUTE,
        BIND,
        MODEL,
        PLAN,
        NODE,
        REVIEW,
        COMPILE,
        CACHE,
        SHARE,
        CONNECT,
        EXECUTE,
        STORE,
        QUALITY,
        VALUES,
        PERSIST,
        DISPATCH
    }

    public enum Outcome {
        QUALITY_HELD,
        REVIEW_BLOCKED,
        EMPTY,
        DATA,
        REPORT,
        CACHE_HIT,
        CACHE_MISS,
        CACHE_BYPASS,
        CACHE_ONLY_MISS,
        CACHE_UNAVAILABLE,
        MODEL_FALLBACK
    }

    /** 一个操作的多个并行节点会共同使用同一个观察器。 */
    public interface Listener {
        String id();

        default @Nullable Span begin(Stage stage, @Nullable Span parent) {
            return null;
        }

        default @Nullable String traceparent() {
            return null;
        }

        void started(Stage stage);

        void finished(Stage stage, long nanos, String result);

        void outcome(Outcome outcome);
    }

    @FunctionalInterface
    public interface Binding extends AutoCloseable {
        @Override
        void close();
    }

    private OperationContext() {}

    public static @Nullable Listener current() {
        var frame = CURRENT.get();
        return frame == null ? null : frame.listener();
    }

    public static Binding bind(@Nullable Listener listener) {
        return install(listener == null ? null : new Frame(listener, null));
    }

    private static Binding install(@Nullable Frame frame) {
        var old = CURRENT.get();
        restore(frame);
        return () -> restore(old);
    }

    private static void restore(@Nullable Frame frame) {
        if (frame == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(frame);
        }
    }

    /** 只向显式开启的出站链路传递随机 W3C 编号，不透传请求头或 baggage。 */
    public static void inject(java.net.http.HttpRequest.Builder request) {
        var frame = CURRENT.get();
        if (frame == null) {
            return;
        }
        notifySafely(() -> {
            var span = frame.span();
            String value = span == null ? frame.listener().traceparent() : span.header();
            if (value != null) {
                request.setHeader("traceparent", value);
            }
        });
    }

    public static Executor propagate(Executor worker) {
        return task -> worker.execute(wrap(task));
    }

    public static Runnable wrap(Runnable task) {
        Frame captured = CURRENT.get();
        return () -> {
            try (var ignored = install(captured)) {
                task.run();
            }
        };
    }

    public static <T> Callable<T> callable(Callable<T> task) {
        Frame captured = CURRENT.get();
        return () -> {
            try (var ignored = install(captured)) {
                return task.call();
            }
        };
    }

    public static void outcome(Outcome value) {
        Listener listener = current();
        if (listener != null) {
            notifySafely(() -> listener.outcome(value));
        }
    }

    @FunctionalInterface
    public interface Timing {
        void finish(String result);
    }

    public static Timing start(Stage stage) {
        Listener listener = current();
        if (listener == null) {
            return ignored -> {};
        }
        notifySafely(() -> listener.started(stage));
        long start = System.nanoTime();
        Frame previous = CURRENT.get();
        try {
            Span next = listener.begin(stage, previous == null ? null : previous.span());
            if (next != null) {
                Frame frame = new Frame(listener, next);
                CURRENT.set(frame);
                return result -> {
                    if (CURRENT.get() == frame) {
                        restore(previous);
                    }
                    notifySafely(() -> next.end(result));
                    finish(listener, stage, start, result);
                };
            }
        } catch (RuntimeException ignored) {
            /* 追踪失败不能中断实际操作。 */
        }
        return result -> finish(listener, stage, start, result);
    }

    public static <T extends @Nullable Object> T measure(Stage stage, Supplier<T> task) {
        Timing timing = start(stage);
        try {
            T result = task.get();
            timing.finish("ok");
            return result;
        } catch (RuntimeException ex) {
            timing.finish(failure(ex));
            throw ex;
        }
    }

    public static String failure(Throwable error) {
        // 只按异常类型和业务码归类，不读取可能含敏感参数的异常文本。
        Throwable cause = error;
        for (int i = 0; i < 8 && cause != null; i++, cause = cause.getCause()) {
            if (cause instanceof BiException e && e.code() == ErrorCode.QUERY_TIMEOUT
                    || cause instanceof HttpTimeoutException
                    || cause instanceof SocketTimeoutException
                    || cause instanceof SQLTimeoutException
                    || cause instanceof TimeoutException) {
                return "timeout";
            }
        }
        return "error";
    }

    private static void finish(Listener listener, Stage stage, long start, String result) {
        long elapsed = System.nanoTime() - start;
        notifySafely(() -> listener.finished(stage, elapsed, result));
    }

    private static void notifySafely(Runnable callback) {
        try {
            callback.run();
        } catch (RuntimeException ignored) {
            // 可选诊断不可阻断业务或覆盖原错误。
        }
    }
}
