package io.staffos.app.diagnostics;

import io.staffos.agent.event.EventType;
import io.staffos.common.ErrorCode;
import io.staffos.common.OperationContext;
import io.staffos.common.OperationContext.Outcome;
import io.staffos.common.OperationContext.Stage;
import io.staffos.common.Scope;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;

/** 每次提交独立，节点可并行。只累计阶段耗时，不保留请求、结果或异常文本。 */
final class Operation implements OperationContext.Listener {
    private final String id = UUID.randomUUID().toString();
    private final long start = System.nanoTime();
    private final Instant at = Instant.now();
    private final String tenant;
    private final String owner;
    private final String entry;
    private final Diagnostics service;
    private final @Nullable QuestionTrace trace;
    private final Map<Stage, Timing> stages = new LinkedHashMap<>();
    private @Nullable String session;
    private String status = "RUNNING";
    private String outcome = "UNKNOWN";
    private String reason = "";
    private String cache = "";
    private boolean fallback;
    private boolean nodeFailed;
    private boolean modelTimeout;
    private boolean reported;
    private boolean analysis;
    private boolean accepted;
    private boolean responded;
    private final OperationSignals signals = new OperationSignals();

    synchronized void parent(@Nullable String id) {
        signals.parent = id;
    }

    synchronized void version(long version) {
        signals.version = version;
    }

    private long published;
    private @Nullable Snapshot terminal;

    Operation(Scope scope, String entry, Diagnostics service) {
        this(scope, entry, service, null);
    }

    Operation(Scope scope, String entry, Diagnostics service, @Nullable QuestionTrace trace) {
        this.trace = trace;
        tenant = scope.tenant();
        owner = scope.userId();
        this.entry = entry;
        this.service = service;
        analysis = !"ASK".equals(entry);
        started(Stage.DISPATCH);
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public OperationContext.@Nullable Span begin(
            Stage stage, OperationContext.@Nullable Span parent) {
        return trace == null ? null : trace.begin(stage, parent);
    }

    @Override
    public @Nullable String traceparent() {
        return trace == null ? null : trace.header();
    }

    private void export(Snapshot result) {
        if (trace != null) {
            service.export(trace, result);
        }
    }

    private static final class Timing {
        long elapsed;
        int running;
        long since;
        boolean failed;
    }

    record Step(String stage, long elapsedMs, boolean done, boolean failed) {}

    record Snapshot(
            String operationId,
            String entry,
            Instant startedAt,
            long elapsedMs,
            String status,
            String outcome,
            String reason,
            List<Step> stages,
            String cache,
            boolean fallback,
            boolean late,
            long timeoutMs,
            OperationSignals.Facts facts,
            ReleaseVersion.@Nullable BuildRef release) {}

    private long timeout() {
        return analysis ? service.analysisMs : service.askMs;
    }

    private Snapshot snapshot(String state) {
        long now = System.nanoTime();
        long elapsed = TimeUnit.NANOSECONDS.toMillis(now - start);
        var steps =
                stages.entrySet().stream()
                        .map(e -> {
                            Timing t = e.getValue();
                            long ongoing = t.running > 0 ? Math.max(0, now - t.since) : 0;
                            return new Step(
                                    e.getKey().name(),
                                    TimeUnit.NANOSECONDS.toMillis(t.elapsed + ongoing),
                                    t.running == 0,
                                    t.failed);
                        })
                        .toList();
        return new Snapshot(
                id,
                entry,
                at,
                elapsed,
                state,
                outcome,
                reason.isEmpty() && modelTimeout ? "MODEL_TIMEOUT" : reason,
                steps,
                cache,
                fallback,
                elapsed > timeout(),
                timeout(),
                signals.freeze(
                        analysis,
                        trace == null ? null : trace.key(state, elapsed > timeout(), fallback)),
                service.release());
    }

    @Override
    public synchronized void started(Stage stage) {
        if (terminal != null) {
            return;
        }
        if (stage == Stage.PLAN) {
            analysis = true;
        }
        var t = stages.computeIfAbsent(stage, k -> new Timing());
        if (t.running++ == 0) {
            t.since = System.nanoTime();
        }
        if (accepted
                && (System.nanoTime() - published > 100_000_000L
                        || stage == Stage.MODEL
                        || stage == Stage.EXECUTE)) {
            publish();
        }
    }

    @Override
    public synchronized void finished(Stage stage, long nanos, String result) {
        Timing t = stages.get(stage);
        if (t != null && t.running > 0) {
            t.running--;
            if (t.running == 0) {
                // 同阶段并发节点只累计时间区间的并集。
                t.elapsed += Math.max(0, System.nanoTime() - t.since);
            }
            if (stage == Stage.MODEL && "timeout".equals(result)) {
                modelTimeout = true;
            }
            t.failed |= !"ok".equals(result);
            service.stage(stage, nanos, result);
        }
    }

    @Override
    public synchronized void outcome(Outcome value) {
        switch (value) {
            case MODEL_FALLBACK -> fallback = true;
            case CACHE_BYPASS, CACHE_UNAVAILABLE, CACHE_ONLY_MISS, CACHE_HIT, CACHE_MISS ->
                    cache = value.name().substring(6);
            case QUALITY_HELD, REVIEW_BLOCKED -> outcome = value.name();
            default -> {
                if (!blocked()) {
                    outcome = value.name();
                }
            }
        }
    }

    private boolean blocked() {
        return outcome.equals("QUALITY_HELD") || outcome.equals("REVIEW_BLOCKED");
    }

    private void publish() {
        published = System.nanoTime();
        service.project(tenant, owner, session, terminal == null ? snapshot(status) : terminal);
    }

    void response(int code, @Nullable String askSession) {
        Snapshot initial;
        String resolvedSession;
        boolean ok = code >= 200 && code < 300;
        synchronized (this) {
            if (responded) {
                return;
            }
            responded = true;
            service.acceptance(entry, code);
            if (terminal != null) {
                return;
            }
            finishDispatch(ok);
            if (ok) {
                if (session == null) {
                    session = askSession;
                }
                initial = snapshot(status);
            } else {
                status = "REJECTED";
                reason =
                        switch (code) {
                            case 429 -> "RATE_LIMITED";
                            case 409 -> "CONFLICT";
                            case 403 -> "PERMISSION_DENIED";
                            case 404 -> "NOT_FOUND";
                            default -> code >= 500 ? "INTERNAL" : "INVALID_REQUEST";
                        };
                terminal = snapshot(status);
                initial = terminal;
            }
            resolvedSession = session;
            published = System.nanoTime();
        }
        service.projectInitial(tenant, owner, resolvedSession, initial);
        if (ok) {
            synchronized (this) {
                if (terminal == null) {
                    accepted = true;
                    published = System.nanoTime();
                }
            }
        } else {
            export(initial);
        }
    }

    private void finishDispatch(boolean ok) {
        finished(Stage.DISPATCH, System.nanoTime() - start, ok ? "ok" : "error");
    }

    synchronized void failed() {
        if (terminal == null) {
            finishDispatch(false);
            status = "FAILED";
            reason = "INTERNAL";
            complete(snapshot(status));
        }
    }

    private void complete(Snapshot result) {
        terminal = result;
        publish();
        service.completed(result);
        export(result);
    }

    /** 在保存事件前构造快照，只有写入成功后才确认轮次结束。 */
    synchronized @Nullable Snapshot prepare(String sid, String type, Map<String, Object> payload) {
        if (terminal != null) {
            if (EventType.TURN_DONE.equals(type)) {
                service.duplicate();
            }
            return null;
        }
        session = sid;
        signals.observe(type, payload);
        switch (type) {
            case EventType.PLAN_PROPOSED -> analysis = true;
            case EventType.OUT_OF_SCOPE -> outcome = "OUT_OF_SCOPE";
            case EventType.CLARIFICATION -> outcome = "CLARIFICATION";
            case EventType.DIALOGUE -> outcome = "DIALOGUE";
            case EventType.GOAL_PROGRESS -> outcome = "DATA";
            case EventType.NODE_FAILED -> nodeFailed = true;
            case EventType.REPORT -> {
                reported = true;
                if (!blocked()) {
                    outcome = "REPORT";
                }
            }
            case EventType.ANSWER -> {
                if (!blocked() && !"EMPTY".equals(outcome) && payload.containsKey("result")) {
                    outcome = "DATA";
                }
            }
            case EventType.ERROR -> {
                reason = "INTERNAL";
                for (ErrorCode code : ErrorCode.values()) {
                    if (code.name().equals(payload.get("code"))) {
                        reason = code.name();
                    }
                }
            }
            case EventType.TURN_DONE -> {
                return ending(payload);
            }
            default -> {
                /* 非终态事件不改变技术状态。 */
            }
        }
        return null;
    }

    private Snapshot ending(Map<String, Object> payload) {
        finishDispatch(true);
        if ("plan".equals(payload.get("awaiting"))) {
            outcome = "CONFIRMATION";
        }
        if ("clarification".equals(payload.get("awaiting"))) {
            outcome = "CLARIFICATION";
        }
        if (nodeFailed
                && !reported
                && !blocked()
                && reason.isEmpty()
                && !Boolean.TRUE.equals(payload.get("stopped"))) {
            reason = "NODE_FAILED";
        }
        String end = "COMPLETED";
        if (Boolean.TRUE.equals(payload.get("stopped"))) {
            end = "STOPPED";
        } else if (Boolean.TRUE.equals(payload.get("error")) || !reason.isEmpty()) {
            end = reason.equals("QUERY_TIMEOUT") ? "TIMEOUT" : "FAILED";
            if (reason.isEmpty()) {
                reason = "INTERNAL";
            }
        }
        return snapshot(end);
    }

    synchronized void committed(Snapshot result) {
        if (terminal == null) {
            complete(result);
        }
    }
}
