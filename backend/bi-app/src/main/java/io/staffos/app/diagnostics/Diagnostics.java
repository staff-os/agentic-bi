package io.staffos.app.diagnostics;

import io.micrometer.core.instrument.MeterRegistry;
import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.OperationContext;
import io.staffos.common.Scope;
import jakarta.annotation.PreDestroy;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 终态凭据随事件保存，过程投影允许丢弃，绝不重做业务动作。 */
@Service
public class Diagnostics {
    private ReleaseVersion.@Nullable BuildRef build;

    @org.springframework.beans.factory.annotation.Autowired
    void bindRelease(ReleaseVersion version) {
        build = version.current();
    }

    ReleaseVersion.@Nullable BuildRef release() {
        return build;
    }

    private @Nullable TraceSink traces;

    @org.springframework.beans.factory.annotation.Autowired
    void tracing(TraceSink sink) {
        this.traces = sink;
    }

    @Nullable QuestionTrace startTrace(String entry, jakarta.servlet.http.HttpServletRequest req) {
        return traces == null ? null : traces.start(entry, req);
    }

    void export(QuestionTrace trace, Operation.Snapshot result) {
        safely(() -> trace.close(result));
    }

    private final JdbcClient db;
    private final JsonMapper json;
    private final MeterRegistry meters;
    final long askMs;
    final long analysisMs;
    private final int days;
    private final ThreadPoolExecutor writer =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(1024),
                    Thread.ofPlatform().daemon().name("bi-diagnostics").factory());

    public Diagnostics(
            JdbcClient db,
            JsonMapper json,
            MeterRegistry meters,
            @Value("${bi.diagnostics.ask-ms:30000}") long askMs,
            @Value("${bi.diagnostics.analysis-ms:300000}") long analysisMs,
            @Value("${bi.diagnostics.retention-days:7}") int days) {
        this.db = db;
        this.json = json;
        this.meters = meters;
        safely(() -> {
            for (String key :
                    List.of(
                            "bi.operation.overdue",
                            "bi.telemetry.dropped",
                            "bi.delivery.gap",
                            "bi.operation.duplicate")) {
                meters.counter(key);
            }
        });
        this.askMs = Math.clamp(askMs, 1, 3600000);
        this.analysisMs = Math.clamp(analysisMs, 1, 3600000);
        this.days = Math.clamp(days, 1, 90);
    }

    @PreDestroy
    void close() {
        writer.shutdown();
    }

    /** 观测失败不应改变原响应。 */
    private void safely(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            try {
                meters.counter("bi.telemetry.dropped").increment();
            } catch (RuntimeException ignored) {
                /* 采集器自身也可能已关闭。 */
            }
        }
    }

    private void async(Runnable action) {
        safely(() -> writer.execute(() -> safely(action)));
    }

    public static void link(@Nullable String source) {
        if (OperationContext.current() instanceof Operation op) {
            op.parent(source);
        }
    }

    public static void version(long version) {
        if (OperationContext.current() instanceof Operation op) {
            op.version(version);
        }
    }

    public static String currentId() {
        var listener = OperationContext.current();
        return listener == null ? "" : listener.id();
    }

    public void failure() {
        if (OperationContext.current() instanceof Operation op) {
            safely(op::failed);
        }
    }

    public record Terminal(@Nullable String encoded, Runnable commit) {}

    private static final Terminal NONE = new Terminal(null, () -> {});

    public Terminal prepare(String session, String type, Map<String, Object> payload) {
        if (OperationContext.current() instanceof Operation op) {
            try {
                var snapshot = op.prepare(session, type, payload);
                if (snapshot != null) {
                    return new Terminal(
                            json.writeValueAsString(snapshot),
                            () -> safely(() -> op.committed(snapshot)));
                }
            } catch (RuntimeException ex) {
                safely(() -> meters.counter("bi.telemetry.dropped").increment());
            }
        }
        return NONE;
    }

    void acceptance(String entry, int code) {
        String result =
                switch (code) {
                    case 403 -> "denied";
                    case 409 -> "conflict";
                    case 429 -> "limited";
                    default -> code >= 500 ? "failed" : code >= 400 ? "invalid" : "accepted";
                };
        safely(() ->
                meters.counter("bi.operation.acceptance", "entry", entry, "result", result)
                        .increment());
    }

    void stage(OperationContext.Stage stage, long nanos, String result) {
        safely(() ->
                meters.timer("bi.operation.stage", "stage", stage.name(), "result", result)
                        .record(nanos, TimeUnit.NANOSECONDS));
    }

    void completed(Operation.Snapshot s) {
        safely(() -> {
            meters.counter(
                            "bi.operation.completed",
                            "entry",
                            s.entry(),
                            "status",
                            s.status(),
                            "outcome",
                            s.outcome())
                    .increment();
            String result =
                    "STOPPED".equals(s.status())
                            ? "stopped"
                            : s.late() ? "late" : "COMPLETED".equals(s.status()) ? "ok" : "error";
            meters.timer("bi.operation.duration", "entry", s.entry(), "result", result)
                    .record(s.elapsedMs(), TimeUnit.MILLISECONDS);
        });
    }

    void projectInitial(
            String tenant, String owner, @Nullable String session, Operation.Snapshot s) {
        safely(() -> {
            if (writer.isShutdown()) {
                meters.counter("bi.telemetry.dropped").increment();
                return;
            }
            String body = json.writeValueAsString(s);
            var due = Timestamp.from(s.startedAt().plusMillis(s.timeoutMs()));
            try {
                db.sql(
                                """
                                INSERT INTO operation_diagnostic(tenant,id,owner,session_id,started_at,deadline,state,summary)
                                VALUES (?,?,?,?,?,?,?,?)
                                """)
                        .params(
                                tenant,
                                s.operationId(),
                                owner,
                                session,
                                Timestamp.from(s.startedAt()),
                                due,
                                s.status(),
                                body)
                        .update();
            } catch (DuplicateKeyException ignored) {
                /* 终态投影已先落库时保留已有终态，不覆盖也不计为重复终态。 */
            }
        });
    }

    private int updateProjection(
            String tenant,
            @Nullable String session,
            Operation.Snapshot s,
            String body,
            Timestamp due) {
        return db.sql(
                        """
                        UPDATE operation_diagnostic SET session_id=COALESCE(session_id,?), deadline=?, state=?, summary=?
                        WHERE tenant=? AND id=? AND (state='RUNNING' OR (state='TIMEOUT' AND ? <> 'RUNNING'))
                        """)
                .params(session, due, s.status(), body, tenant, s.operationId(), s.status())
                .update();
    }

    void project(String tenant, String owner, @Nullable String session, Operation.Snapshot s) {
        async(() -> {
            String body = json.writeValueAsString(s);
            var due = Timestamp.from(s.startedAt().plusMillis(s.timeoutMs()));
            int changed = updateProjection(tenant, session, s, body, due);
            if (changed == 0) {
                try {
                    db.sql(
                                    """
                                    INSERT INTO operation_diagnostic(tenant,id,owner,session_id,started_at,deadline,state,summary)
                                    VALUES (?,?,?,?,?,?,?,?)
                                    """)
                            .params(
                                    tenant,
                                    s.operationId(),
                                    owner,
                                    session,
                                    Timestamp.from(s.startedAt()),
                                    due,
                                    s.status(),
                                    body)
                            .update();
                } catch (DuplicateKeyException duplicate) {
                    if (updateProjection(tenant, session, s, body, due) == 0) {
                        meters.counter("bi.operation.duplicate").increment();
                    }
                }
            }
        });
    }

    public void stream(boolean resume) {
        safely(() ->
                meters.counter("bi.delivery.connection", "mode", resume ? "resume" : "open")
                        .increment());
    }

    void duplicate() {
        safely(() -> meters.counter("bi.operation.duplicate").increment());
    }

    public void gap() {
        safely(() -> meters.counter("bi.delivery.gap").increment());
    }

    public void disconnected() {
        safely(() -> meters.counter("bi.delivery.disconnect").increment());
    }

    public void sent(SessionEvent e, boolean resumed) {
        if (e.operationId() != null && EventType.TURN_DONE.equals(e.type())) {
            var observed = Instant.now();
            async(() -> {
                int changed =
                        db.sql(
                                        """
                                        UPDATE session_event SET delivery_level=1
                                        WHERE session_id=? AND seq=? AND operation_id=? AND delivery_level=0
                                        """)
                                .params(e.sessionId(), e.seq(), e.operationId())
                                .update();
                if (changed == 1 || resumed) {
                    delivery(
                            e.sessionId(),
                            e.seq(),
                            e.operationId(),
                            resumed ? "SSE_RESUME" : "SSE_SEND",
                            observed);
                }
            });
        }
    }

    /** 使用事件序号定位原始追踪，跨实例恢复不依赖当前线程或本地缓存。 */
    private void delivery(String sid, long seq, String id, String stage, Instant at) {
        if (traces == null || !traces.enabled()) {
            return;
        }
        db.sql(
                        """
                        SELECT operation_terminal FROM session_event WHERE session_id=? AND seq=? AND operation_id=?
                        AND type='turn_done' AND operation_terminal IS NOT NULL AND diagnosed_at>=?
                        """)
                .params(sid, seq, id, cutoff())
                .query(String.class)
                .optional()
                .ifPresent(body -> {
                    var s = json.readValue(body, Operation.Snapshot.class);
                    if (id.equals(s.operationId())) {
                        traces.delivery(s, stage, at, at);
                    }
                });
    }

    Timestamp cutoff() {
        return Timestamp.from(Instant.now().minus(Duration.ofDays(days)));
    }

    @Scheduled(fixedDelayString = "${bi.diagnostics.sweep:PT15S}")
    public void expire() {
        async(() -> {
            int n =
                    db.sql(
                                    """
                                    UPDATE operation_diagnostic SET state='TIMEOUT'
                                    WHERE state='RUNNING' AND deadline < ? AND NOT EXISTS (
                                      SELECT 1 FROM session_event e WHERE e.operation_id=operation_diagnostic.id AND e.type='turn_done')
                                    """)
                            .param(Timestamp.from(Instant.now()))
                            .update();
            if (n > 0) {
                meters.counter("bi.operation.overdue").increment(n);
            }
        });
    }

    @Scheduled(initialDelayString = "PT30S", fixedDelayString = "PT1H")
    public void cleanup() {
        async(() -> {
            var limit = cutoff();
            db.sql("DELETE FROM operation_diagnostic WHERE started_at<?").param(limit).update();
            db.sql(
                            """
                            UPDATE session_event SET operation_id=NULL,diagnosed_at=NULL, operation_terminal=NULL, delivery_level=0,
                            delivery_mode=NULL, first_ms=NULL, render_ms=NULL
                            WHERE operation_id IS NOT NULL AND diagnosed_at<?
                            """)
                    .param(limit)
                    .update();
        });
    }

    public record DiagnosticSummary(
            String operationId,
            String entry,
            Instant startedAt,
            long elapsedMs,
            String status,
            String outcome,
            String reason,
            List<Operation.Step> stages,
            String cache,
            boolean fallback,
            boolean late,
            String delivery,
            @Nullable String mode,
            @Nullable Long firstMs,
            @Nullable Long renderMs,
            @Nullable String traceId,
            boolean sampled) {}

    private DiagnosticSummary view(
            String body,
            String delivery,
            @Nullable String mode,
            @Nullable Long first,
            @Nullable Long render) {
        var s = json.readValue(body, Operation.Snapshot.class);
        var trace = s.facts() == null ? null : s.facts().trace();
        boolean running = "RUNNING".equals(s.status());
        long elapsed =
                running
                        ? Math.max(0, Duration.between(s.startedAt(), Instant.now()).toMillis())
                        : s.elapsedMs();
        boolean overdue = running && elapsed > s.timeoutMs();
        return new DiagnosticSummary(
                s.operationId(),
                s.entry(),
                s.startedAt(),
                elapsed,
                overdue ? "TIMEOUT" : s.status(),
                s.outcome(),
                overdue ? "MISSING_TERMINAL" : s.reason(),
                running
                        ? s.stages().stream()
                                .map(step ->
                                        step.done()
                                                ? step
                                                : new Operation.Step(
                                                        step.stage(),
                                                        step.elapsedMs()
                                                                + Math.max(
                                                                        0, elapsed - s.elapsedMs()),
                                                        false,
                                                        step.failed()))
                                .toList()
                        : s.stages(),
                s.cache(),
                s.fallback(),
                s.late() || overdue,
                delivery,
                mode,
                first,
                render,
                trace == null ? null : trace.traceId(),
                trace != null && trace.sampled());
    }

    private static BiException missing() {
        return new BiException(ErrorCode.NOT_FOUND, "未找到可查看的诊断记录");
    }

    public DiagnosticSummary read(Scope scope, String id) {
        // 优先读取已提交的终态，即使异步投影丢失，跨节点也可查证。
        var terminal =
                db.sql(
                                """
                                SELECT e.operation_terminal,e.delivery_level,e.delivery_mode,e.first_ms,e.render_ms
                                FROM session_event e JOIN chat_session c ON c.id=e.session_id
                                WHERE e.operation_id=? AND e.type='turn_done' AND e.operation_terminal IS NOT NULL
                                AND c.tenant=? AND (c.owner=? OR ?) AND e.diagnosed_at>=? ORDER BY e.seq LIMIT 1
                                """)
                        .params(id, scope.tenant(), scope.userId(), scope.isAdmin(), cutoff())
                        .query((r, i) ->
                                view(
                                        r.getString(1),
                                        switch (r.getInt(2)) {
                                            case 1 -> "SENT";
                                            case 2 -> "RECEIVED";
                                            case 3 -> "FAILED";
                                            case 4 -> "RENDERED";
                                            default -> "SAVED";
                                        },
                                        r.getString(3),
                                        r.getObject(4, Long.class),
                                        r.getObject(5, Long.class)))
                        .optional();
        if (terminal.isPresent()) {
            return terminal.get();
        }
        return db.sql(
                        """
                        SELECT summary FROM operation_diagnostic WHERE tenant=? AND id=? AND (owner=? OR ?) AND started_at>=?
                        """)
                .params(scope.tenant(), id, scope.userId(), scope.isAdmin(), cutoff())
                .query((r, i) -> view(r.getString(1), "UNKNOWN", null, null, null))
                .optional()
                .orElseThrow(Diagnostics::missing);
    }

    public void receipt(
            Scope scope,
            String id,
            long seq,
            String kind,
            String mode,
            @Nullable Long first,
            @Nullable Long render) {
        int level =
                switch (kind) {
                    case "received" -> 2;
                    case "failed" -> 3;
                    case "rendered" -> 4;
                    default -> throw new BiException(ErrorCode.INVALID_REQUEST, "无效的交付状态");
                };
        String session =
                db.sql(
                                """
                                SELECT e.session_id FROM session_event e JOIN chat_session c ON c.id=e.session_id
                                WHERE e.operation_id=? AND e.seq=? AND e.type='turn_done' AND c.tenant=? AND c.owner=? AND e.diagnosed_at>=?
                                """)
                        .params(id, seq, scope.tenant(), scope.userId(), cutoff())
                        .query(String.class)
                        .optional()
                        .orElseThrow(Diagnostics::missing);
        int changed =
                db.sql(
                                """
                                UPDATE session_event SET delivery_level=?,delivery_mode=?,first_ms=COALESCE(first_ms,?),render_ms=?
                                WHERE session_id=? AND seq=? AND operation_id=? AND delivery_level<?
                                """)
                        .params(
                                level,
                                mode,
                                first,
                                level == 4 ? render : null,
                                session,
                                seq,
                                id,
                                level)
                        .update();
        if (changed == 1) {
            if (traces != null && traces.enabled()) {
                var observed = Instant.now();
                String stage =
                        switch (level) {
                            case 2 -> "RECEIVED";
                            case 3 -> "DISPLAY_FAILED";
                            default -> "RENDERED";
                        };
                async(() -> delivery(session, seq, id, stage, observed));
            }
            safely(() -> {
                meters.counter("bi.delivery.receipt", "kind", kind, "mode", mode).increment();
                if (level == 4 && first != null) {
                    meters.timer("bi.delivery.first", "mode", mode)
                            .record(first, TimeUnit.MILLISECONDS);
                }
                if (level == 4 && render != null) {
                    meters.timer("bi.delivery.render", "mode", mode)
                            .record(render, TimeUnit.MILLISECONDS);
                }
            });
        }
    }
}
