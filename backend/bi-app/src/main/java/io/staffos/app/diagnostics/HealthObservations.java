package io.staffos.app.diagnostics;

import io.micrometer.core.instrument.MeterRegistry;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.OperationContext;
import io.staffos.common.Scope;
import io.staffos.dashboard.DashboardService.ExportFile;
import io.staffos.metrics.MetricService.VersionSwitch;
import jakarta.annotation.PreDestroy;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.IntConsumer;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 业务提交后再投影口径变动，组件只记录授权后的服务端耗时和结果。 */
@Component
public class HealthObservations {
    private final JdbcClient db;
    private final MeterRegistry meters;
    private final ThreadPoolExecutor writer =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(1024),
                    Thread.ofPlatform().daemon().name("bi-data-health").factory());

    public HealthObservations(JdbcClient db, MeterRegistry meters) {
        this.db = db;
        this.meters = meters;
    }

    @PreDestroy
    void shutdown() {
        writer.shutdown();
    }

    private void safe(Runnable work) {
        try {
            work.run();
        } catch (RuntimeException ex) {
            try {
                meters.counter("bi.telemetry.dropped").increment();
            } catch (RuntimeException ignored) {
                /* 观测故障不能中断原请求。 */
            }
        }
    }

    private void enqueue(Runnable work) {
        safe(() -> writer.execute(() -> safe(work)));
    }

    public void switched(VersionSwitch event) {
        safe(() -> {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(
                        new TransactionSynchronization() {
                            @Override
                            public void afterCommit() {
                                save(event);
                            }
                        });
            } else {
                save(event);
            }
        });
    }

    private void save(VersionSwitch event) {
        var now = Timestamp.from(Instant.now());
        enqueue(() ->
                db.sql(
                                """
                                INSERT INTO diagnostic_caliber(tenant,metric_key,from_version,to_version,rolled_back,switched_at)
                                VALUES (?,?,?,?,?,?)
                                """)
                        .params(
                                event.tenant(),
                                event.metric(),
                                event.before(),
                                event.after(),
                                event.rollback(),
                                now)
                        .update());
    }

    public <T> T capture(
            Scope scope,
            String board,
            @Nullable String batch,
            String kind,
            Function<IntConsumer, T> task) {
        Instant start = Instant.now();
        long tick = System.nanoTime();
        int[] version = {0};
        String result = "OK";
        try {
            var data = task.apply(rev -> version[0] = rev);
            if (data instanceof ExportFile file && file.failed() > 0) {
                result = file.widgets() == file.failed() ? "FAILED" : "PARTIAL";
            }
            return data;
        } catch (RuntimeException ex) {
            result =
                    Thread.currentThread().isInterrupted()
                            ? "CANCELLED"
                            : ex instanceof BiException e && e.code() == ErrorCode.PERMISSION_DENIED
                                    ? "DENIED"
                                    : "timeout".equals(OperationContext.failure(ex))
                                            ? "TIMEOUT"
                                            : "FAILED";
            throw ex;
        } finally {
            if (version[0] > 0) {
                var elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - tick);
                var sample =
                        new Sample(scope.tenant(), board, version[0], kind, start, elapsed, result);
                safe(() -> record(sample, batch, scope.userId()));
            }
        }
    }

    private record Sample(
            String tenant,
            String board,
            int version,
            String kind,
            Instant start,
            long elapsed,
            String result) {}

    private void record(Sample s, @Nullable String batch, String owner) {
        // 隔离不同查看者，批次只用于同看板同版本内聚合，不加入指标标签。
        String key =
                batch != null && batch.matches("[0-9a-f]{32}")
                        ? batch
                        : UUID.randomUUID().toString();
        String group = Hashing.sha256(s.tenant() + "|" + owner + "|" + key);
        enqueue(() ->
                db.sql(
                                """
                                INSERT INTO diagnostic_widget(tenant,dashboard_id,revision,batch_key,kind,started_at,ended_at,elapsed_ms,outcome)
                                VALUES(?,?,?,?,?,?,?,?,?)
                                """)
                        .params(
                                s.tenant(),
                                s.board(),
                                s.version(),
                                group,
                                s.kind(),
                                s.start().toEpochMilli(),
                                s.start().toEpochMilli() + s.elapsed(),
                                s.elapsed(),
                                s.result())
                        .update());
        meters.timer("bi.dashboard.request", "kind", s.kind(), "result", s.result())
                .record(s.elapsed(), TimeUnit.MILLISECONDS);
    }

    @Scheduled(initialDelayString = "PT45S", fixedDelayString = "PT1H")
    void clean() {
        var cutoff = Timestamp.from(Instant.now().minus(Duration.ofDays(7)));
        enqueue(() ->
                db.sql("DELETE FROM diagnostic_widget WHERE started_at<?")
                        .param(cutoff.getTime())
                        .update());
        enqueue(() ->
                db.sql("DELETE FROM diagnostic_caliber WHERE switched_at<?")
                        .param(cutoff)
                        .update());
    }
}
