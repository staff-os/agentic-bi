package io.staffos.app.intelligence;

import io.micrometer.core.instrument.MeterRegistry;
import io.staffos.agent.AgentService;
import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.MultilingualQueries.Mode;
import io.staffos.app.intelligence.BusinessExplorer.Prepared;
import io.staffos.app.intelligence.BusinessRouting.Result;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 在同一会话占位内预判与执行。持久化事件只记录卡片引用，展示内容重新鉴权。 */
@Service
public class BusinessTurnService {
    private final AgentService agent;
    private final BusinessExplorer explorer;
    private final QueryPilots pilots;
    private final SemanticRepository semantics;
    private final SessionEventStore events;
    private final QueryService queries;
    private final MeterRegistry meters;
    private final ConcurrentHashMap<String, Card> active = new ConcurrentHashMap<>();

    public BusinessTurnService(
            AgentService agent,
            BusinessExplorer explorer,
            QueryPilots pilots,
            SemanticRepository semantics,
            SessionEventStore events,
            QueryService queries,
            MeterRegistry meters) {
        this.agent = agent;
        this.explorer = explorer;
        this.pilots = pilots;
        this.semantics = semantics;
        this.events = events;
        this.queries = queries;
        this.meters = meters;
    }

    private record Context(
            String session,
            Scope scope,
            List<String> datasets,
            long revision,
            long version,
            String access,
            Map<String, String> batches) {}

    private record Card(
            String key,
            Context context,
            long origin,
            long parent,
            Result result,
            Result initial,
            @Nullable Prepared preview,
            Instant expires,
            boolean clarified) {}

    public record Action(
            long cardSeq,
            String action,
            @Nullable String option,
            @Nullable String asOf,
            List<String> datasets) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void unknown(String name, Object value) {
            throw invalid();
        }

        public void validate() {
            if (cardSeq < 1
                    || action == null
                    || datasets == null
                    || datasets.size() > 3
                    || !Set.of("select", "setAsOf", "confirm", "adjust", "cancel").contains(action)
                    || "select".equals(action) != (option != null)
                    || "setAsOf".equals(action) != (asOf != null)
                    || option != null && (option.isBlank() || option.length() > 100)
                    || asOf != null && (asOf.isBlank() || asOf.length() > 40)) {
                throw invalid();
            }
        }
    }

    private static BiException invalid() {
        return new BiException(ErrorCode.INVALID_REQUEST, "请按当前卡片提供的条件操作。");
    }

    private static BiException stale() {
        return new BiException(ErrorCode.CONFLICT, "该选项已失效，请重新核对条件。");
    }

    /** 每次请求独立持有。派发失败时不会消费卡片，也不占用后续提问。 */
    public final class Route {
        private @Nullable Runnable task;

        public boolean business() {
            return task != null;
        }

        public boolean dispatch() {
            if (task == null) {
                return false;
            }
            task.run();
            return true;
        }

        public void inspect(
                String id, Scope scope, String text, List<String> datasets, boolean fresh) {
            Mode mode = Mode.OFF;
            try {
                var setting = pilots.current(scope.tenant());
                mode = setting.businessChatMode();
                if (mode == Mode.OFF) {
                    return;
                }
                var model = semantics.current(scope);
                Card card = fresh ? null : active.get(id);
                if (mode == Mode.ACTIVE
                        && card != null
                        && valid(card, scope, datasets)
                        && !agent.businessRouter().forbidsBusinessQuery(text)) {
                    Result reply =
                            BusinessRouting.acknowledgement(text)
                                    ? card.result()
                                    : card.result().reply(text);
                    long seq = latest(card);
                    if (seq > 0 && reply != null) {
                        task = () -> replace(card, seq, scope, text, reply);
                        return;
                    }
                }
                decide(id, scope, text, datasets, setting, model);
            } catch (RuntimeException ex) {
                if (mode == Mode.SHADOW) {
                    count(mode, "ERROR");
                    return;
                }
                if (mode != Mode.ACTIVE) {
                    throw ex;
                }
                task = () -> stop(id, scope, datasets, text, "当前可用范围内无法完整核对条件，请重新提问。");
            }
        }

        private void decide(
                String id,
                Scope scope,
                String text,
                List<String> datasets,
                QueryPilots.PilotSettings setting,
                SemanticModel model) {
            var mode = setting.businessChatMode();
            boolean explicit = BusinessRouting.historical(text);
            if (agent.businessRouter().forbidsBusinessQuery(text)) {
                return;
            }
            if (!agent.businessRouter().businessCandidate(text, scope)
                    || GoalQuestion.matches(text)) {
                if (mode == Mode.ACTIVE
                        && explicit
                        && agent.businessRouter().businessDataRequest(text)) {
                    task = () -> stop(id, scope, datasets, text, "请将历史归属查询单独提问，原条件未执行。");
                }
                return;
            }
            if (!explicit && model.ontologyAssets().isEmpty()) {
                return;
            }
            var catalog = explorer.catalog(scope, datasets);
            Result result = BusinessRouting.probe(id, text, datasets, catalog, model, queries);
            count(
                    mode,
                    result == null
                            ? "PASS"
                            : result.selection() != null
                                    ? "PREVIEW"
                                    : asking(result) ? "ASK" : "STOP");
            if (mode != Mode.ACTIVE) {
                return;
            }
            if (result == null) {
                if (explicit) {
                    task = () -> stop(id, scope, datasets, text, "当前可用范围内无法核对归属关系。");
                }
                return;
            }
            var selection = result.selection();
            if (!setting.temporal()
                    && (explicit
                            || asking(result)
                            || selection != null && !selection.links().isEmpty())) {
                task = () -> stop(id, scope, datasets, text, "当前未启用历史归属查询，请联系管理员核对。");
                return;
            }
            var context = context(id, scope, datasets, setting.revision(), model, catalog);
            task = () -> start(context, text, result);
        }
    }

    public Route route() {
        return new Route();
    }

    private void count(Mode mode, String result) {
        try {
            meters.counter("bi.question.business", "mode", mode.name(), "result", result)
                    .increment();
        } catch (RuntimeException unavailable) {
            // 监控异常不能影响会话或触发重复执行。
        }
    }

    private Context context(
            String id,
            Scope scope,
            List<String> datasets,
            long revision,
            SemanticModel model,
            BusinessExplorer.Browse catalog) {
        var batches = new LinkedHashMap<String, String>();
        for (var object : catalog.objects()) {
            var asset = OntologyPaths.resolve(model, scope, object.ref(), datasets);
            var source =
                    model.dataset(asset.dataset()).orElseThrow(OntologyPaths::hidden).dataSource();
            batches.computeIfAbsent(source, queries::currentDataVersion);
        }
        return new Context(
                id,
                scope,
                List.copyOf(datasets),
                revision,
                model.version(),
                queries.accessFingerprint(scope),
                Map.copyOf(batches));
    }

    private boolean current(Context c, Scope who, List<String> datasets) {
        return c.scope().tenant().equals(who.tenant())
                && c.scope().userId().equals(who.userId())
                && c.datasets().equals(datasets)
                && c.revision() == pilots.current(who.tenant()).revision()
                && c.version() == semantics.current(who).version()
                && c.access().equals(queries.accessFingerprint(who))
                && c.batches().entrySet().stream()
                        .allMatch(e -> e.getValue().equals(queries.currentDataVersion(e.getKey())));
    }

    private boolean valid(Card card, Scope who, List<String> datasets) {
        return card.expires().isAfter(Instant.now()) && current(card.context(), who, datasets);
    }

    private static boolean asking(Result result) {
        return result.precision() != null || !result.options().isEmpty();
    }

    private SessionEvent user(
            String id, Scope who, List<String> datasets, String text, long parent) {
        return userMessage(id, text, parent, agent.limitedTo(datasets, who));
    }

    private SessionEvent userMessage(
            String id, String text, long parent, List<Map<String, String>> datasets) {
        var message = new LinkedHashMap<String, Object>();
        message.put("text", text);
        message.put("fresh", true);
        message.put("datasets", datasets);
        if (parent > 0) {
            message.put("parentCardSeq", parent);
        }
        var user = events.append(id, EventType.USER_MESSAGE, message);
        events.append(id, EventType.INTENT, Map.of("intent", "QUERY"));
        return user;
    }

    private void stop(String id, Scope scope, List<String> datasets, String text, String reason) {
        clear(id);
        user(id, scope, datasets, text, 0);
        finish(id, reason);
    }

    private void finish(String id, String reason) {
        events.append(id, EventType.DIALOGUE, Map.of("text", reason, "source", "ontology"));
        events.append(id, EventType.TURN_DONE, Map.of());
    }

    private void start(Context c, String text, Result result) {
        clear(c.session());
        var message = user(c.session(), c.scope(), c.datasets(), text, 0);
        run(c.session(), () -> present(c, message.seq(), 0, result, result, false));
    }

    /** 接收前已核对来源序号。排队期间卡片可能过期，仍要给已接收的请求一个完整轮次。 */
    private void resume(Card card, long seq, Scope scope, String text, Runnable task) {
        var c = card.context();
        var id = c.session();
        run(
                id,
                () -> {
                    List<Map<String, String>> datasets;
                    try {
                        datasets = agent.limitedTo(c.datasets(), scope);
                    } catch (BiException changed) {
                        // 排队期间限定范围可能失效。只记录本次操作，不再展示旧范围的名称。
                        userMessage(id, text, seq, List.of());
                        throw stale();
                    }
                    userMessage(id, text, seq, datasets);
                    if (!valid(card, scope, c.datasets()) || !active.remove(id, card)) {
                        throw stale();
                    }
                    try {
                        task.run();
                    } finally {
                        discard(card);
                    }
                });
    }

    private void replace(Card card, long seq, Scope scope, String text, Result next) {
        var c = card.context();
        var renewed =
                new Context(
                        c.session(),
                        scope,
                        c.datasets(),
                        c.revision(),
                        c.version(),
                        c.access(),
                        c.batches());
        resume(
                card,
                seq,
                scope,
                text,
                () -> present(renewed, card.origin(), seq, next, card.initial(), true));
    }

    private void present(
            Context c, long origin, long parent, Result result, Result initial, boolean clarified) {
        if (!current(c, c.scope(), c.datasets())) {
            throw stale();
        }
        String id = c.session();
        var selection = result.selection();
        if (selection == null && !asking(result)) {
            finish(id, result.prompt());
            return;
        }
        var prepared =
                selection == null
                        ? null
                        : explorer.prepareInterpreted(c.scope(), selection, c.revision());
        String key = UUID.randomUUID().toString();
        var card =
                new Card(
                        key,
                        c,
                        origin,
                        parent,
                        result,
                        initial,
                        prepared,
                        prepared == null ? Instant.now().plusSeconds(300) : prepared.expires(),
                        clarified);
        if (active.size() >= 20000) {
            discard(card);
            throw OntologyPaths.invalid("TOO_MANY_CHOICES", "待处理的查询较多，请稍后重新提问。");
        }
        active.put(id, card);
        events.append(
                id,
                prepared == null ? EventType.BUSINESS_CHOICE : EventType.BUSINESS_PREVIEW,
                Map.of("cardKey", key, "originSeq", origin));
        events.append(
                id,
                EventType.TURN_DONE,
                Map.of("awaiting", prepared == null ? "business_choice" : "business_confirm"));
    }

    private long latest(Card card) {
        long found = 0;
        for (var e : events.after(card.context().session(), card.origin())) {
            if (card.key().equals(e.payload().get("cardKey"))) {
                found = e.seq();
            } else if (EventType.USER_MESSAGE.equals(e.type())) {
                found = 0;
            }
        }
        return found;
    }

    /** 占位后、返回接收前校验卡片，真正执行时仍需重新鉴权。 */
    public Runnable action(String id, Scope scope, Action action, UnaryOperator<QueryResult> mask) {
        action.validate();
        var card = active.get(id);
        if (card == null
                || !valid(card, scope, action.datasets())
                || latest(card) != action.cardSeq()) {
            throw stale();
        }
        var result = card.result();
        return switch (action.action()) {
            case "confirm" -> {
                if (card.preview() == null) {
                    throw invalid();
                }
                yield () -> confirm(card, scope, action, mask);
            }
            case "cancel" -> () -> end(card, scope, action, "取消查询", "已取消，本次没有取数。");
            case "adjust" -> {
                if (card.preview() == null) {
                    throw invalid();
                }
                yield asking(card.initial())
                        ? () -> replace(card, action.cardSeq(), scope, "调整条件", card.initial())
                        : () -> end(card, scope, action, "调整条件", "请编辑原问题后重新核对。");
            }
            case "select" -> {
                var choice =
                        result.options().stream()
                                .filter(o -> o.id().equals(action.option()))
                                .findFirst()
                                .orElseThrow(BusinessTurnService::invalid);
                var next = result.select(choice.id());
                yield () -> replace(card, action.cardSeq(), scope, "已选择归属条件", next);
            }
            case "setAsOf" -> {
                if (!"DATE".equals(result.precision()) && !"TIMESTAMP".equals(result.precision())) {
                    throw invalid();
                }
                var next = result.asOf(Objects.requireNonNull(action.asOf()));
                yield () -> replace(card, action.cardSeq(), scope, "已指定观察时点", next);
            }
            default -> throw invalid();
        };
    }

    private void end(Card card, Scope scope, Action action, String text, String reason) {
        String id = card.context().session();
        resume(
                card,
                action.cardSeq(),
                scope,
                text,
                () -> {
                    count(Mode.ACTIVE, "cancel".equals(action.action()) ? "CANCEL" : "ADJUST");
                    finish(id, reason);
                });
    }

    private void confirm(Card card, Scope scope, Action action, UnaryOperator<QueryResult> mask) {
        String id = card.context().session();
        resume(
                card,
                action.cardSeq(),
                scope,
                "确认取数",
                () -> {
                    var request =
                            new BusinessExplorer.Execute(
                                    id,
                                    Objects.requireNonNull(card.preview()).id(),
                                    action.datasets());
                    explorer.confirm(scope, request, mask, card.clarified());
                    count(Mode.ACTIVE, "EXECUTED");
                });
    }

    private void run(String id, Runnable task) {
        try {
            task.run();
        } catch (RuntimeException ex) {
            clear(id);
            boolean expired =
                    ex instanceof BiException conflict && conflict.code() == ErrorCode.CONFLICT;
            String message =
                    expired
                            ? stale().getMessage()
                            : ex instanceof BiException failure
                                            && failure.code() == ErrorCode.INVALID_QUERY
                                    ? failure.getMessage()
                                    : "当前可用范围内无法核对条件，请重新提问。";
            events.append(
                    id,
                    EventType.ERROR,
                    Map.of("message", message, "code", expired ? "CONFLICT" : "INVALID_QUERY"));
            events.append(id, EventType.TURN_DONE, Map.of("error", true));
        }
    }

    public SessionEvent visible(SessionEvent e, Scope who) {
        if (!EventType.BUSINESS_PREVIEW.equals(e.type())
                && !EventType.BUSINESS_CHOICE.equals(e.type())) {
            return e;
        }
        Card card = active.get(e.sessionId());
        var fields = new LinkedHashMap<String, Object>();
        if (card != null
                && card.key().equals(e.payload().get("cardKey"))
                && valid(card, who, card.context().datasets())
                && !events.hasAnyTypeAfter(
                        e.sessionId(), e.seq(), Set.of(EventType.USER_MESSAGE))) {
            var preview = card.preview();
            fields.put("actionable", true);
            fields.put("title", preview == null ? card.result().prompt() : preview.title());
            fields.put("descriptions", preview == null ? List.of() : preview.descriptions());
            fields.put("options", card.result().options());
            if (card.result().precision() != null) {
                fields.put("precision", card.result().precision());
            }
            fields.put("originSeq", card.origin());
            if (card.parent() > 0) {
                fields.put("parentCardSeq", card.parent());
            }
            fields.put("expiresAt", card.expires().toString());
        } else {
            fields.put("originSeq", e.payload().getOrDefault("originSeq", 0));
            fields.put("actionable", false);
            fields.put("title", "该卡片已处理或失效，请重新提问。");
            fields.put("descriptions", List.of());
            fields.put("options", List.of());
        }
        return new SessionEvent(e.sessionId(), e.seq(), e.type(), fields, e.at(), e.operationId());
    }

    private void discard(Card card) {
        var preview = card.preview();
        if (preview != null) {
            explorer.forget(preview);
        }
    }

    public void clear(String id) {
        var old = active.remove(id);
        if (old != null) {
            discard(old);
        }
    }

    @Scheduled(fixedDelayString = "PT1M")
    public void expire() {
        expireAt(Instant.now());
    }

    public void expireAt(Instant now) {
        active.forEach((id, card) -> {
            if (!card.expires().isAfter(now) && active.remove(id, card)) {
                discard(card);
                count(Mode.ACTIVE, "EXPIRED");
            }
        });
    }
}
