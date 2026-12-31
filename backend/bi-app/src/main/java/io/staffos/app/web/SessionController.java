package io.staffos.app.web;

import io.staffos.agent.AgentService;
import io.staffos.agent.Session;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.Turn;
import io.staffos.app.diagnostics.Diagnostics;
import io.staffos.app.intelligence.AnswerEvidence;
import io.staffos.app.intelligence.BusinessExplorer;
import io.staffos.app.intelligence.BusinessTurnService;
import io.staffos.app.store.QuestionFiles;
import io.staffos.app.store.SessionSearch;
import io.staffos.common.Scope;
import io.staffos.evolution.EvolutionService;
import io.staffos.evolution.SettlementCard;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Conversations. Posting a message returns at once; progress arrives as server-sent events, which a
 * client resumes after a disconnect with {@code Last-Event-ID}.
 */
@RestController
@RequestMapping("/api/v1/sessions")
public class SessionController {
    private static final Logger LOG = LoggerFactory.getLogger(SessionController.class);
    private static final long SSE_TIMEOUT_MS = 10 * 60 * 1000L;
    private static final long SSE_HEARTBEAT_SECONDS = 25L;
    private final ScheduledExecutorService heartbeats =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "sse-heartbeat");
                t.setDaemon(true);
                return t;
            });
    private final AgentService agent;
    private final Diagnostics diagnostics;
    private final SessionEventStore events;
    private final EvolutionService evolution;
    private final ExecutorService executor;
    private final io.staffos.app.config.ModelCatalog models;
    private final SessionSearch search;
    private final SessionReports reports;
    private final AnswerEvidence evidence;
    private final BusinessExplorer explorer;
    private final BusinessTurnService business;
    private final QuestionFiles files;

    /** 会话只读服务，原始事件仍须经权限复核。 */
    @org.springframework.stereotype.Component
    public record Readers(
            SessionSearch search,
            SessionReports reports,
            AnswerEvidence evidence,
            BusinessTurnService business) {}

    public SessionController(
            AgentService agent,
            SessionEventStore events,
            EvolutionService evolution,
            ExecutorService agentExecutor,
            io.staffos.app.config.ModelCatalog models,
            Readers readers,
            BusinessExplorer explorer,
            QuestionFiles files,
            Diagnostics diagnostics) {
        this.files = files;
        this.explorer = explorer;
        this.evidence = readers.evidence();
        this.business = readers.business();
        this.models = models;
        this.search = readers.search();
        this.reports = readers.reports();
        this.agent = agent;
        this.diagnostics = diagnostics;
        this.events = events;
        this.evolution = evolution;
        this.executor = agentExecutor;
    }

    /**
     * New session.
     *
     * @param title title
     */
    public record NewSession(@Size(max = 200) String title) {}

    /**
     * A user message.
     *
     * @param text the message
     * @param fresh ask it as a new question, without the previous answer as context
     * @param choice the option picked on a clarification, when the message answers one
     * @param datasets datasets the question is limited to (at most 3)
     */
    public record Message(
            @NotBlank @Size(max = 2000) String text,
            @Nullable Boolean fresh,
            @Valid @Nullable Choice choice,
            @Nullable @Size(max = 3) List<@NotBlank @Size(max = 64) String> datasets,
            @Nullable @Size(max = 64) String modelId,
            @Nullable Integer businessCardsVersion) {}

    /**
     * Changes to a session.
     *
     * @param title new title
     * @param pinned pin or unpin
     */
    public record SessionChange(
            @Nullable @Size(max = 200) String title, @Nullable Boolean pinned) {}

    /**
     * An option picked on a clarification.
     *
     * @param kind replace, append, value or dataset
     * @param text the ambiguous words
     * @param value the chosen metric name, dimension key, dataset key or replacement
     * @param label what the button said
     */
    public record Choice(
            @NotBlank @Pattern(regexp = "replace|append|value|dataset") String kind,
            @NotBlank @Size(max = 2000) String text,
            @NotBlank @Size(max = 200) String value,
            @NotBlank @Size(max = 200) String label) {}

    @Audited("session.create")
    @PostMapping
    public Session create(@RequestBody @Valid NewSession req) {
        String title = req.title() == null || req.title().isBlank() ? "新对话" : req.title();
        return agent.createSession(CurrentScope.get(), title);
    }

    @GetMapping
    public List<Session> list() {
        return agent.sessions(CurrentScope.get());
    }

    /** The caller's conversations whose title or questions contain the text, at most 50. */
    @GetMapping("/search")
    public List<SessionSearch.SessionHit> searchSessions(@RequestParam String q) {
        return search.search(CurrentScope.get(), q);
    }

    @Audited("session.update")
    @PatchMapping("/{id}")
    public Session updateSession(
            @PathVariable String id, @RequestBody @Valid SessionChange change) {
        return agent.updateSession(id, CurrentScope.get(), change.title(), change.pinned());
    }

    @Audited("session.delete")
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteSession(@PathVariable String id) {
        agent.deleteSession(id, CurrentScope.get());
        business.clear(id);
        evolution.forget(id, CurrentScope.get());
        return ResponseEntity.noContent().build();
    }

    @Audited("session.message")
    @PostMapping("/{id}/messages")
    public ResponseEntity<Map<String, Object>> message(
            @PathVariable String id, @RequestBody @Valid Message msg) {
        Scope scope = CurrentScope.get();
        List<String> datasets = java.util.Objects.requireNonNullElse(msg.datasets(), List.of());
        var file = files.resolve(scope, datasets);
        String modelId =
                file == null ? java.util.Objects.requireNonNullElse(msg.modelId(), "") : "rules";
        Choice c = msg.choice();
        AgentService.Ask how =
                new AgentService.Ask(
                        Boolean.TRUE.equals(msg.fresh()),
                        c == null
                                ? null
                                : new Turn.Choice(c.kind(), c.text(), c.value(), c.label()),
                        datasets,
                        modelId);
        var route = business.route();
        try (var pending =
                agent.businessRouter().reserveAsk(id, msg.text(), scope, how, route::dispatch)) {
            models.validateSelection(scope, modelId);
            if (file == null
                    && c == null
                    && explorer.explain(id, msg.text(), scope, how.datasets())) {
                business.clear(id);
                return ResponseEntity.accepted()
                        .body(
                                Map.of(
                                        "operationId",
                                        Diagnostics.currentId(),
                                        "accepted",
                                        true,
                                        "settlementCards",
                                        0));
            }
            Runnable validate =
                    () -> {
                        agent.limitedTo(how.datasets(), scope);
                        if (c != null && "dataset".equals(c.kind())) {
                            agent.limitedTo(List.of(c.value()), scope);
                        }
                    };
            if (file == null) {
                validate.run();
            } else {
                file.run(validate);
            }
            if (file == null
                    && c == null
                    && Integer.valueOf(1).equals(msg.businessCardsVersion())) {
                route.inspect(id, scope, msg.text(), how.datasets(), how.fresh());
            }
            List<SettlementCard> cards =
                    file == null && !route.business()
                            ? evolution.observe(id, msg.text(), scope)
                            : List.of();
            for (SettlementCard card : cards) {
                events.append(id, "settlement_proposed", Map.of("card", card));
            }
            pending.submit(task ->
                    executor.execute(
                            io.staffos.common.OperationContext.wrap(() -> {
                                try {
                                    if (!route.business()) {
                                        business.clear(id);
                                    }
                                    if (file == null) {
                                        task.run();
                                    } else {
                                        file.run(task);
                                    }
                                } catch (RuntimeException ex) {
                                    diagnostics.failure();
                                    LOG.error("异步问数失败，诊断编号 {}", Diagnostics.currentId());
                                }
                            })));
            return ResponseEntity.accepted()
                    .body(
                            Map.of(
                                    "operationId",
                                    Diagnostics.currentId(),
                                    "accepted",
                                    true,
                                    "settlementCards",
                                    cards.size()));
        }
    }

    private SessionEvent visible(SessionEvent e, Scope scope) {
        return business.visible(evidence.visible(agent.visibleEvent(e, scope), scope), scope);
    }

    @Audited("business.action")
    @PostMapping("/{id}/business-actions")
    public ResponseEntity<Map<String, Object>> businessAction(
            @PathVariable String id, @RequestBody BusinessTurnService.Action action) {
        var scope = CurrentScope.get();
        var ready = new java.util.concurrent.atomic.AtomicReference<Runnable>();
        try (var pending = agent.businessRouter().reserveTurn(id, scope, () -> ready.get().run())) {
            ready.set(
                    business.action(
                            id,
                            scope,
                            action,
                            r ->
                                    scope.hasRole(Access.SQL_EXPLORER)
                                            ? r
                                            : QueryController.masked(r)));
            pending.submit(executor);
            return ResponseEntity.accepted()
                    .body(
                            Map.of(
                                    "operationId",
                                    Diagnostics.currentId(),
                                    "accepted",
                                    true,
                                    "settlementCards",
                                    0));
        }
    }

    @GetMapping("/{id}/history")
    public List<SessionEvent> history(
            @PathVariable String id, @RequestParam(defaultValue = "0") long after) {
        Scope scope = CurrentScope.get();
        agent.session(id, scope);
        return events.after(id, after).stream().map(e -> visible(e, scope)).toList();
    }

    /** A report of the conversation as a Markdown file; SQL only for those allowed to see it. */
    @Audited("report.download")
    @GetMapping(path = "/{id}/reports/{seq}/markdown", produces = "text/markdown;charset=UTF-8")
    public ResponseEntity<String> downloadSessionReport(
            @PathVariable String id, @PathVariable long seq) {
        Scope scope = CurrentScope.get();
        agent.session(id, scope);
        SessionReports.ReportFile file = reports.markdown(id, seq, scope);
        return ResponseEntity.ok()
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(file.name(), StandardCharsets.UTF_8)
                                .build()
                                .toString())
                .body(file.text());
    }

    @GetMapping(path = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @PathVariable String id,
            @RequestHeader(name = "Last-Event-ID", required = false) Long lastEventId,
            @RequestParam(required = false) Long after) {
        Scope scope = CurrentScope.get();
        agent.session(id, scope);
        long from = lastEventId != null ? lastEventId : after == null ? 0 : after;
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        var output = new StreamOutput(emitter);
        diagnostics.stream(from > 0);
        output.onClose(diagnostics::disconnected);
        var ordered =
                new OrderedEvents(
                        Math.max(0, from),
                        diagnostics::gap,
                        e -> {
                            if (output.event(visible(e, scope))) {
                                diagnostics.sent(e, from > 0);
                            }
                        });
        try {
            AutoCloseable sub = events.subscribe(id, ordered);
            output.onClose(() -> {
                try {
                    sub.close();
                } catch (Exception ex) {
                    LOG.warn("移除会话事件订阅失败", ex);
                }
            });
            ScheduledFuture<?> ping =
                    heartbeats.scheduleAtFixedRate(
                            output::ping,
                            SSE_HEARTBEAT_SECONDS,
                            SSE_HEARTBEAT_SECONDS,
                            TimeUnit.SECONDS);
            output.onClose(() -> ping.cancel(false));
            events.after(id, from).forEach(ordered);
            return emitter;
        } catch (RuntimeException ex) {
            output.close();
            throw ex;
        }
    }

    /** 实时事件可能先于历史回放到达。只推进连续序号，避免新回答跳过用户提问或口径说明。 */
    static final class OrderedEvents implements Consumer<SessionEvent> {
        private static final int MAX_PENDING = 64;
        private final Map<Long, SessionEvent> pending = new HashMap<>();
        private final Consumer<SessionEvent> output;
        private final Runnable gap;
        private final ReentrantLock lock = new ReentrantLock();
        private long sent;

        OrderedEvents(long sent, Consumer<SessionEvent> output) {
            this(sent, () -> {}, output);
        }

        OrderedEvents(long sent, Runnable gap, Consumer<SessionEvent> output) {
            this.gap = gap;
            this.sent = sent;
            this.output = output;
        }

        @Override
        public void accept(SessionEvent event) {
            lock.lock();
            try {
                if (event.seq() <= sent) {
                    return;
                }
                pending.put(event.seq(), event);
                drainLocked();
                if (pending.size() > MAX_PENDING) {
                    gap.run();
                    long minSeq =
                            pending.keySet().stream()
                                    .mapToLong(Long::longValue)
                                    .min()
                                    .orElse(sent + 1);
                    sent = minSeq - 1;
                    drainLocked();
                }
            } finally {
                lock.unlock();
            }
        }

        private void drainLocked() {
            SessionEvent next;
            while ((next = pending.remove(sent + 1)) != null) {
                output.accept(next);
                sent = next.seq();
            }
        }
    }

    /** 每条连接独立清理。断线可能发生在订阅返回之前，后注册的清理动作也必须执行一次。 */
    static final class StreamOutput {
        private final SseEmitter emitter;
        private final CompletableFuture<Void> closed = new CompletableFuture<>();

        StreamOutput(SseEmitter emitter) {
            this.emitter = emitter;
            emitter.onCompletion(this::close);
            emitter.onTimeout(this::close);
            emitter.onError(t -> close());
        }

        void onClose(Runnable cleanup) {
            closed.thenRun(cleanup);
        }

        void close() {
            closed.complete(null);
        }

        boolean event(SessionEvent e) {
            return write(
                    SseEmitter.event()
                            .id(String.valueOf(e.seq()))
                            .name(e.type())
                            .data(e, MediaType.APPLICATION_JSON));
        }

        void ping() {
            write(SseEmitter.event().comment("ping"));
        }

        private boolean write(SseEmitter.SseEventBuilder data) {
            if (closed.isDone()) {
                return false;
            }
            try {
                emitter.send(data);
                return true;
            } catch (IOException | IllegalStateException ex) {
                // 容器负责结束失败的异步请求。再次调用 completeWithError 可能触发非法二次派发。
                close();
                return false;
            }
        }
    }
}
