package io.staffos.agent.nlq;

import io.staffos.common.OperationContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** 仅在一次同步模型调用期间收集有界结果码和用量。不会记录问题、响应、地址或异常。 */
public final class ModelCallTrace implements AutoCloseable {
    private static final ThreadLocal<ModelCallTrace> CURRENT = new ThreadLocal<>();
    private final ModelCallTrace previous;
    private final java.util.function.IntFunction<Permit> guard;
    private @org.jspecify.annotations.Nullable Blocked blocked;

    public interface Permit {
        int outputLimit();

        void finish(Attempt a);
    }

    public static final class Blocked extends io.staffos.common.BiException {
        private static final long serialVersionUID = 1L;
        private final boolean allowRules;

        public Blocked(boolean allowRules, String reason) {
            super(io.staffos.common.ErrorCode.RATE_LIMITED, reason);
            this.allowRules = allowRules;
        }

        public boolean allowRules() {
            return allowRules;
        }
    }

    /** 输入只传长度。必须在每次网络发送前取得授权；负数表示客户端无法限制输出。 */
    public static int authorize(int inputSize) {
        var trace = CURRENT.get();
        if (trace == null || trace.attempts.isEmpty()) {
            return 0;
        }
        trace.check();
        try {
            var permit = trace.guard.apply(inputSize);
            trace.attempts.getLast().permit = permit;
            return permit == null ? 0 : permit.outputLimit();
        } catch (Blocked denial) {
            trace.blocked = denial;
            trace.attempts.removeLast();
            throw denial;
        }
    }

    /** 解析器即使捕获了调用异常也不能自行决定回退。 */
    public void check() {
        if (blocked != null) {
            throw blocked;
        }
    }

    private final List<Attempt> attempts = new ArrayList<>();

    public enum Result {
        OK,
        ERROR,
        TIMEOUT,
        LIMITED,
        INVALID,
        REJECTED
    }

    public static final class Attempt {
        private Permit permit;
        private final Instant at = Instant.now();
        private Result result = Result.OK;
        private long millis;
        private long input = -1;
        private long output = -1;
        private long total = -1;

        public Instant at() {
            return at;
        }

        public Result result() {
            return result;
        }

        public long millis() {
            return millis;
        }

        public long input() {
            return input;
        }

        public long output() {
            return output;
        }

        public long total() {
            return total;
        }
    }

    public ModelCallTrace() {
        this(ignored -> null);
    }

    public ModelCallTrace(java.util.function.IntFunction<Permit> guard) {
        this.guard = guard;
        previous = CURRENT.get();
        CURRENT.set(this);
    }

    public List<Attempt> attempts() {
        return List.copyOf(attempts);
    }

    public static <T> T measure(Supplier<T> request) {
        var trace = CURRENT.get();
        if (trace == null) {
            return request.get();
        }
        var attempt = new Attempt();
        trace.attempts.add(attempt);
        long start = System.nanoTime();
        try {
            return request.get();
        } catch (RuntimeException ex) {
            if (attempt.result == Result.OK) {
                attempt.result =
                        "timeout".equals(OperationContext.failure(ex))
                                ? Result.TIMEOUT
                                : Result.ERROR;
            }
            throw ex;
        } finally {
            attempt.millis = (System.nanoTime() - start) / 1_000_000;
            if (attempt.permit != null) {
                attempt.permit.finish(attempt);
            }
        }
    }

    public static void note(Result result) {
        var trace = CURRENT.get();
        if (trace != null && !trace.attempts.isEmpty()) {
            var a = trace.attempts.getLast();
            if (a.result == Result.OK) {
                a.result = result;
            }
        }
    }

    public static void usage(long input, long output, long total) {
        var trace = CURRENT.get();
        if (trace != null && !trace.attempts.isEmpty()) {
            var a = trace.attempts.getLast();
            a.input = input;
            a.output = output;
            a.total = total;
        }
    }

    @Override
    public void close() {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }
}
