package io.staffos.app.diagnostics;

import io.micrometer.core.instrument.MeterRegistry;
import io.staffos.app.diagnostics.QueryTickets.Job;
import io.staffos.app.diagnostics.QueryTickets.Policy;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.OperationContext;
import io.staffos.query.exec.QueryScheduler;
import io.staffos.query.exec.RowSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 公平队列只管理仓库实际执行段。按租户轮转，同一租户先来先服务。 */
@Component
public class FairQueries implements QueryScheduler {
    private final QueryTickets tickets;
    private final MeterRegistry meters;
    final Policy policy;
    private final ConcurrentHashMap<String, Active> running = new ConcurrentHashMap<>();

    public FairQueries(
            QueryTickets tickets,
            MeterRegistry meters,
            @Value("${BI_FAIR_GLOBAL:16}") int global,
            @Value("${BI_FAIR_TENANT:8}") int tenant,
            @Value("${BI_FAIR_QUEUE:128}") int queue,
            @Value("${BI_FAIR_TENANT_QUEUE:32}") int tenantQueue,
            @Value("${BI_FAIR_WAIT_MS:5000}") long waitMs) {
        this.tickets = tickets;
        this.meters = meters;
        policy =
                new Policy(
                        global,
                        Math.min(tenant, global),
                        queue,
                        Math.min(tenantQueue, queue),
                        waitMs);
    }

    private static final class Active implements Stop {
        private final AtomicBoolean stop = new AtomicBoolean();
        private final Thread owner = Thread.currentThread();
        private final long deadline;
        private volatile @Nullable Statement active;
        private long renewed;

        Active(long deadline) {
            this.deadline = deadline;
        }

        @Override
        public void attach(Statement statement) {
            this.active = statement;
            if (stop.get()) {
                cancelStatement(statement);
            }
        }

        @Override
        public boolean cancelled() {
            return stop.get() || owner.isInterrupted() || timedOut();
        }

        boolean timedOut() {
            return System.nanoTime() - deadline >= 0;
        }

        void request() {
            var statement = active;
            if (stop.compareAndSet(false, true) && statement != null) {
                Thread.startVirtualThread(() -> cancelStatement(statement));
            }
        }

        private static void cancelStatement(Statement statement) {
            try {
                statement.cancel();
            } catch (SQLException | RuntimeException ignored) {
                // 数据库驱动可能不支持取消。实际返回前不提前释放资源。
            }
        }
    }

    private static BiException refused(String outcome) {
        return switch (outcome) {
            case "REJECTED" ->
                    new BiException(ErrorCode.RATE_LIMITED, "查询队列已满，请稍后重试；若持续繁忙请联系管理员检查查询资源");
            case "QUEUE_TIMEOUT" -> new BiException(ErrorCode.QUERY_TIMEOUT, "查询排队超时，尚未取数，请稍后重试");
            case "TIMEOUT" -> new BiException(ErrorCode.QUERY_TIMEOUT, "查询已超过执行时限");
            case "CANCELLED" -> new BiException(ErrorCode.CONFLICT, "查询已取消");
            default -> new BiException(ErrorCode.INTERNAL, "暂时无法分配查询资源，请稍后重试");
        };
    }

    /** 为排队者设置有限轮询间隔。每次尝试后都释放元库连接。 */
    private String await(Job job, long started) {
        boolean first = true;
        long wait = Math.min(job.budgetMs(), policy.waitMs());
        try {
            while (!Thread.currentThread().isInterrupted()) {
                String state = tickets.acquire(job, policy, first);
                if (!"WAITING".equals(state)) {
                    return state;
                }
                first = false;
                long remaining = wait - millis(started);
                if (remaining <= 0) {
                    return "QUEUE_TIMEOUT";
                }
                Thread.sleep(Math.min(remaining, 75));
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException ex) {
            return "UNAVAILABLE";
        }
        return "CANCELLED";
    }

    private static long millis(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    @Override
    public RowSet schedule(String tenant, Kind kind, Duration timeout, Work work) {
        var job =
                new Job(
                        UUID.randomUUID().toString(),
                        tenant,
                        kind,
                        Instant.now(),
                        Math.max(1, timeout.toMillis()));
        long start = System.nanoTime();
        long deadline = start + TimeUnit.MILLISECONDS.toNanos(job.budgetMs());
        var active = new Active(deadline);
        String state = await(job, start);
        long admitted = System.nanoTime();
        boolean granted = "RUNNING".equals(state);
        long rows = 0;
        try {
            if (!granted) {
                throw refused(state);
            }
            running.put(job.ticket(), active);
            state = "FAILED";
            if (active.cancelled()) {
                state = active.timedOut() ? "TIMEOUT" : "CANCELLED";
                throw refused(state);
            }
            RowSet data;
            try {
                data =
                        work.execute(
                                Duration.ofNanos(Math.max(1, deadline - System.nanoTime())),
                                active);
            } catch (RuntimeException failure) {
                if (active.cancelled()) {
                    state = active.timedOut() ? "TIMEOUT" : "CANCELLED";
                    throw refused(state);
                }
                if ("timeout".equals(OperationContext.failure(failure))) {
                    state = "TIMEOUT";
                }
                throw failure;
            }
            rows = data.rows().size();
            if (active.cancelled()) {
                state = active.timedOut() ? "TIMEOUT" : "CANCELLED";
                throw refused(state);
            }
            state = "DONE";
            if (!complete(
                    job,
                    state,
                    TimeUnit.NANOSECONDS.toMillis(admitted - start),
                    millis(admitted),
                    rows)) {
                throw refused("CANCELLED");
            }
            return data;
        } finally {
            running.remove(job.ticket());
            if (!"DONE".equals(state)) {
                complete(
                        job,
                        state,
                        TimeUnit.NANOSECONDS.toMillis(admitted - start),
                        granted ? millis(admitted) : 0,
                        rows);
            }
        }
    }

    private boolean complete(Job job, String status, long wait, long run, long rows) {
        boolean interrupted = Thread.interrupted();
        try {
            boolean recorded;
            try {
                recorded = tickets.finish(job, status, wait, run, rows);
            } catch (RuntimeException failure) {
                dropped();
                // 另一节点可能已经取消。无法确认终态时不交付或缓存本次结果。
                if ("DONE".equals(status)) {
                    throw refused("UNAVAILABLE");
                }
                return false;
            }
            if (!recorded && "DONE".equals(status)) {
                return false;
            }
            try {
                meters.timer("bi.query.wait", "kind", job.kind().name(), "result", status)
                        .record(wait, TimeUnit.MILLISECONDS);
            } catch (RuntimeException failure) {
                dropped();
            }
            return true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void dropped() {
        try {
            meters.counter("bi.telemetry.dropped").increment();
        } catch (RuntimeException ignored) {
            /* 观测失败不得重做业务查询。 */
        }
    }

    // 独立于 Spring 的固定延迟任务。慢周报可能正占用共享调度线程并等待这里取消 SQL。
    private final java.util.concurrent.ScheduledExecutorService watchdog =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon().name("bi-query-watchdog").factory());

    @jakarta.annotation.PostConstruct
    void startWatchdog() {
        watchdog.scheduleWithFixedDelay(this::poll, 250, 250, TimeUnit.MILLISECONDS);
    }

    @jakarta.annotation.PreDestroy
    void stopWatchdog() {
        watchdog.shutdownNow();
    }

    void poll() {
        if (running.isEmpty()) {
            return;
        }
        running.forEach((key, active) -> {
            if (active.cancelled()) {
                active.request();
            }
        });
        try {
            for (var id : tickets.cancellations()) {
                signal(id);
            }
            running.forEach((id, active) -> {
                long now = System.nanoTime();
                if (active.timedOut()
                        && (active.renewed == 0
                                || now - active.renewed >= TimeUnit.SECONDS.toNanos(15))) {
                    tickets.renew(id);
                    active.renewed = now;
                }
            });
        } catch (RuntimeException failure) {
            dropped();
        }
    }

    void signal(String id) {
        var active = running.get(id);
        if (active != null) {
            active.request();
        }
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1H")
    public void clean() {
        tickets.clean();
    }
}
