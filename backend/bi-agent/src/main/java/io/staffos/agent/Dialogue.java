package io.staffos.agent;

import io.staffos.agent.AgentService.Ask;
import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.ConditionalQueries;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionCheck;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.agent.route.Intent;
import io.staffos.agent.route.IntentPilot;
import io.staffos.agent.route.IntentPolicy;
import io.staffos.agent.route.IntentRouter;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 会话分流只结束非取数轮次。混合请求先解释口径，再交由原有问数引擎完成。 */
record Dialogue(
        SemanticRepository semantics,
        QuestionParser parser,
        IntentRouter router,
        SessionEventStore events,
        io.staffos.query.QueryService queries,
        LanguageRouting languages) {
    Dialogue(
            SemanticRepository semantics,
            QuestionParser parser,
            IntentRouter router,
            SessionEventStore events,
            io.staffos.query.QueryService queries) {
        this(semantics, parser, router, events, queries, new LanguageRouting());
    }

    record Result(
            Intent intent,
            String text,
            @Nullable QuestionFrame previous,
            boolean lost,
            @Nullable EditHistory history,
            @Nullable ParseOutcome reading) {
        Result(Intent intent, String text, @Nullable QuestionFrame previous) {
            this(intent, text, previous, false, null, null);
        }

        Result(Intent intent, String text, @Nullable QuestionFrame previous, boolean lost) {
            this(intent, text, previous, lost, null, null);
        }
    }

    /**
     * 分别保留最近的分析条件和用户在目录中明确了解的对象，寒暄不重置任何一项。
     *
     * @param lost 之前只有追问、没有任何结果
     */
    private record Context(
            @Nullable QuestionFrame previous,
            String metric,
            String dataset,
            boolean lost,
            @Nullable EditHistory history) {}

    private Context context(String sessionId, Scope scope, Ask how) {
        if (how.fresh()) {
            return new Context(null, "", "", false, null);
        }
        var all = events.after(sessionId, 0);
        var history = EditHistory.before(all, all.isEmpty() ? 0 : all.getLast().seq());
        String metric = "";
        String dataset = "";
        boolean focused = false;
        boolean asked = false;
        for (int i = all.size() - 1; i >= 0; i--) {
            var event = all.get(i);
            if (EventType.BUSINESS_CHOICE.equals(event.type())
                    || EventType.BUSINESS_PREVIEW.equals(event.type())
                    || "ontology".equals(event.payload().get("source"))) {
                return new Context(null, "", "", true, null);
            }
            if (EventType.GOAL_PROGRESS.equals(event.type())) {
                break;
            }
            var p = event.payload();
            if (EventType.ANSWER.equals(event.type())) {
                var last = history.last();
                if (last == null || !canContinue(history, all.getLast(), scope)) {
                    return new Context(null, metric, dataset, history.pending() != null, null);
                }
                if (!history.reusable(
                        queries, scope, history.pending() == null ? List.of() : how.datasets())) {
                    return new Context(null, metric, dataset, true, null);
                }
                var frame = EditHistory.context(last, queries);
                return new Context(frame, metric, dataset, false, history);
            }
            asked |= EventType.CLARIFICATION.equals(event.type());
            if (!focused
                    && EventType.DIALOGUE.equals(event.type())
                    && (p.containsKey("metric") || p.containsKey("dataset"))) {
                focused = true;
                if (visibleEvent(event, scope).payload().containsKey("catalogVersion")) {
                    metric = p.getOrDefault("metric", "").toString();
                    dataset = p.getOrDefault("dataset", "").toString();
                }
            }
            if (EventType.USER_MESSAGE.equals(event.type())
                    && Boolean.TRUE.equals(p.get("fresh"))) {
                break;
            }
        }
        return new Context(null, metric, dataset, asked, null);
    }

    /** 上一轮未得出结果且本轮措辞像追问时直接要求补全条件，返回 true 表示已发出澄清。 */
    boolean rejectLostFollowUp(String sessionId, String message, Turn turn, Scope scope) {
        if (!turn.lost()
                || !io.staffos.agent.nlq.RuleBasedQuestionParser.incomplete(
                        message, io.staffos.agent.nlq.Day.of(queries, scope))) {
            return false;
        }
        clarify(
                sessionId,
                message,
                new ParseOutcome.Clarify(
                        "上一个问题还没有查出结果，不能沿用它的条件。请把时间、筛选条件和指标说完整。", "replace", message, List.of()));
        return true;
    }

    /** 校验追问能否沿用上一轮结果；已加载且复用通过的历史直接返回源事件序号，否则返回 -1。 */
    long followUpParent(SessionEvent user, Scope scope, @Nullable EditHistory loadedHistory) {
        if (loadedHistory != null && loadedHistory.source() > 0) {
            return loadedHistory.source();
        }
        var history = EditHistory.before(events, user);
        return canContinue(history, user, scope) && history.reusable(queries, scope, List.of())
                ? history.source()
                : -1;
    }

    /** 只有本次确实在回答最近的追问时才沿用起点。历史点选和失败的编辑不能解锁上文。 */
    boolean canContinue(EditHistory state, SessionEvent user, Scope scope) {
        var pending = state.pending();
        return pending == null
                || EventType.CLARIFICATION.equals(pending.type())
                        && pending.payload().get("resumeFrom") instanceof Number from
                        && from.longValue() == state.source()
                        && ChoiceReplay.selected(user, pending, semantics.current(scope), scope);
    }

    /** 回放时按当前权限校验目录快照，避免撤权后从旧卡片读取业务定义。 */
    public SessionEvent visibleEvent(SessionEvent e, Scope scope) {
        if (EventType.DIALOGUE.equals(e.type())
                && e.payload().containsKey("visibility")
                && (!scope.permissionFingerprint().equals(e.payload().get("visibility"))
                        || !String.valueOf(semantics.current(scope).version())
                                .equals(e.payload().get("catalogVersion")))) {
            return new SessionEvent(
                    e.sessionId(),
                    e.seq(),
                    e.type(),
                    Map.of("text", "数据目录或权限已更新，请重新提问。"),
                    e.at(),
                    e.operationId());
        }
        return e;
    }

    private Intent classify(
            String text, SemanticModel model, Scope scope, Ask how, boolean hasPrevious) {
        return io.staffos.common.OperationContext.measure(
                io.staffos.common.OperationContext.Stage.ROUTE,
                () -> classifyIntent(text, model, scope, how, hasPrevious));
    }

    private Intent classifyIntent(
            String text, SemanticModel model, Scope scope, Ask how, boolean hasPrevious) {
        if (how.choice() != null) {
            return router.dataRoute(text);
        }
        Intent intent = router.route(text);
        // 分组名可能也是日常话题。仅在分组以外明确提及授权指标时重判，原文仍交给解析器核验。
        if (intent == Intent.CHAT) {
            var outside = router.withoutGroupingClause(text);
            if (outside.isPresent()
                    && router.route(outside.get()) == Intent.QUERY
                    && new SemanticSearch()
                            .mentions(model, outside.get(), scope).stream()
                                    .filter(h -> h.kind() == SemanticSearch.Kind.METRIC)
                                    .map(h -> model.metric(h.key()).orElseThrow())
                                    .anyMatch(m -> SemanticSearch.queryable(model, m, scope))) {
                return Intent.QUERY;
            }
        }
        if (intent == Intent.ANALYSIS
                && !IntentRouter.dataCue(text)
                && new SemanticSearch().mentions(model, text, scope).isEmpty()) {
            return predictIntent(text, model, scope, how, hasPrevious);
        }
        if (intent == Intent.UNKNOWN && !router.forbidsQuery(text)) {
            return predictIntent(text, model, scope, how, hasPrevious);
        }
        if (intent != Intent.QUERY || IntentRouter.dataCue(text)) {
            return intent;
        }
        if (!new SemanticSearch().mentions(model, text, scope).isEmpty()
                || model.verifiedQueries(scope.tenant()).stream()
                        .anyMatch(v -> v.question().equalsIgnoreCase(text.strip()))) {
            return Intent.QUERY;
        }
        return predictIntent(text, model, scope, how, hasPrevious);
    }

    private Intent predictIntent(
            String text, SemanticModel model, Scope scope, Ask how, boolean hasPrevious) {
        if (hasPrevious && router.isFollowUpCue(text)) {
            return Intent.UNKNOWN;
        }
        try {
            var predicted = parser.classify(text, scope, how.modelId());
            if (predicted == Intent.CHAT
                    || predicted == Intent.HELP
                    || predicted == Intent.METADATA
                    || predicted == Intent.DISCOVERY) {
                return predicted;
            }
        } catch (io.staffos.agent.nlq.ModelCallTrace.Blocked denied) {
            throw denied;
        } catch (RuntimeException ignored) {
            // 模型不可用或返回非约定标签时，继续使用本地引导，禁止自动执行模型给出的指令。
        }
        var limited = DatasetLimits.limitTo(model, how.datasets());
        if (!parser.recommend(text, limited, scope, how.modelId()).isEmpty()) {
            return Intent.DISCOVERY;
        }
        return Intent.UNKNOWN;
    }

    SessionEvent userMessage(
            String sessionId,
            String message,
            Ask how,
            List<Map<String, String>> limited,
            Scope scope) {
        var choice = how.choice();
        Map<String, Object> said = new java.util.LinkedHashMap<>();
        said.put("text", message);
        if (!how.modelId().isBlank()) {
            said.put("modelId", how.modelId());
        }
        if (how.fresh()) {
            said.put("fresh", true);
        }
        if (choice != null) {
            said.put("choice", choice.label());
            said.put("choiceRef", ChoiceReplay.reference(choice, semantics.current(scope), scope));
        }
        if (!limited.isEmpty()) {
            said.put("datasets", limited);
        }
        return events.append(sessionId, EventType.USER_MESSAGE, said);
    }

    /** 先验选项由调用方处理。明确拒绝取数的轮次必须在目标和投影入口前结束。 */
    @Nullable Result dispatch(
            SessionEvent user,
            String text,
            Scope scope,
            Ask how,
            boolean preview,
            AgentService.GoalResponder goals,
            Answers answers,
            @Nullable IntentPilot pilot,
            QuestionCheck checks) {
        String sid = user.sessionId();
        boolean file =
                how.datasets().size() == 1
                        && semantics
                                .current(scope)
                                .dataset(how.datasets().getFirst())
                                .map(io.staffos.semantic.model.Dataset::questionFile)
                                .orElse(false);
        if (file) {
            return handle(sid, text, scope, how);
        }
        if (!preview && how.choice() == null) {
            var interpreted = languageQuery(sid, text, scope, how);
            if (interpreted != null) {
                return interpreted;
            }
        }
        boolean eligible = pilot != null && pilot.enabled(scope.tenant());
        if (eligible) {
            var reply =
                    pilot.suggest(text, router, () -> verified(text, scope), how.choice() != null);
            if (reply != null) {
                localReply(sid, text, scope, how, reply);
                return null;
            }
        }
        if (!preview
                && how.choice() == null
                && goals.answer(sid, text, scope, how.datasets(), events)) {
            return null;
        }
        if (!preview
                && new ProjectionTurn(events, queries, semantics, answers, checks)
                        .handle(user, text, scope, how, parser.usesModel(scope, how.modelId()))) {
            return null;
        }
        var result = handle(sid, text, scope, how);
        if (eligible && !preview && how.choice() == null) {
            pilot.shadow(text, result.intent());
        }
        return result;
    }

    private boolean languageIntent(String text) {
        var intent = router.route(text);
        return intent == Intent.QUERY || intent == Intent.UNKNOWN;
    }

    boolean verified(String text, Scope scope) {
        return semantics.current(scope).verifiedQueries(scope.tenant()).stream()
                .anyMatch(v ->
                        v.status() == VerifiedQueryStatus.ACTIVE
                                && v.question().equalsIgnoreCase(text.strip()));
    }

    private void localReply(
            String sid, String text, Scope scope, Ask how, IntentPolicy.Reply response) {
        var model = semantics.current(scope);
        var limited = DatasetLimits.limitTo(model, how.datasets());
        var reply = new ConversationCatalog(limited, scope).local(response, text);
        reply.put("catalogVersion", String.valueOf(model.version()));
        reply.put("visibility", scope.permissionFingerprint());
        events.append(sid, EventType.INTENT, Map.of("intent", response.intent().name()));
        events.append(sid, EventType.DIALOGUE, reply);
        events.append(sid, EventType.TURN_DONE, Map.of());
    }

    Result handle(String sid, String text, Scope scope, Ask how) {
        var model = semantics.current(scope);

        events.routedVersion(model.version());
        var parts = how.choice() == null ? router.mixed(text).orElse(null) : null;
        Context context = context(sid, scope, how);
        Intent intent =
                parts == null
                        ? classify(text, model, scope, how, context.previous() != null)
                        : Intent.METADATA;
        if (intent == Intent.UNKNOWN && context.previous() != null && router.isFollowUpCue(text)) {
            // 「国网呢」里的简称要到取数时才能核对，认不出时仍会追问。
            intent = Intent.QUERY;
        }
        events.append(
                sid,
                EventType.INTENT,
                parts == null
                        ? Map.of("intent", intent.name())
                        : Map.of("intent", intent.name(), "next", "QUERY"));
        if (intent == Intent.ANALYSIS || intent == Intent.REPORT) {
            if (model.datasets().stream()
                    .anyMatch(io.staffos.semantic.model.Dataset::questionFile)) {
                events.append(
                        sid, EventType.DIALOGUE, Map.of("text", "临时文件暂不支持自动归因和周报，请直接提问要统计的指标与分组。"));
                events.append(sid, EventType.TURN_DONE, Map.of());
                return null;
            }
            return new Result(intent, text, null);
        }
        if (intent == Intent.CHAT) {
            events.append(
                    sid,
                    EventType.DIALOGUE,
                    ConversationCatalog.chat(text, parser, scope, how.modelId()));
            events.append(sid, EventType.TURN_DONE, Map.of());
            return new Result(intent, text, null);
        }
        var previous = context.previous();
        String focus = context.metric();
        if (intent == Intent.QUERY && focus.isBlank()) {
            return new Result(intent, text, previous, context.lost(), context.history(), null);
        }
        var limited = DatasetLimits.limitTo(model, how.datasets());
        if (intent != Intent.QUERY) {
            var reply = respond(intent, text, parts, limited, context, scope, how);
            reply.put("catalogVersion", String.valueOf(model.version()));
            reply.put("visibility", scope.permissionFingerprint());
            events.append(sid, EventType.DIALOGUE, reply);
            if (parts == null || !reply.containsKey("metric")) {
                events.append(sid, EventType.TURN_DONE, Map.of());
                return new Result(intent, text, null);
            }
            text = parts.query();
            focus = reply.get("metric").toString();
            previous = null;
        }
        return query(text, how, scope, model, limited, focus, previous);
    }

    private Map<String, Object> respond(
            Intent intent,
            String text,
            IntentRouter.@Nullable Parts parts,
            SemanticModel limited,
            Context context,
            Scope scope,
            Ask how) {
        var previous = context.previous();
        String ref = context.metric();
        if (ref.isBlank()
                && previous != null
                && previous.metrics().size() == 1
                && context.dataset().isBlank()) {
            ref = previous.metrics().getFirst();
        }
        String question = parts == null ? text : parts.metadata();
        if (parts != null && new SemanticSearch().mentions(limited, question, scope).isEmpty()) {
            question += " " + parts.query();
        }
        return new ConversationCatalog(limited, scope)
                .reply(intent, question, ref, context.dataset(), parser, how.modelId());
    }

    private Result query(
            String text,
            Ask how,
            Scope scope,
            SemanticModel model,
            SemanticModel limited,
            String focus,
            @Nullable QuestionFrame previous) {
        if (!focus.isEmpty()
                && how.choice() == null
                && (previous == null || !previous.metrics().equals(List.of(focus)))
                && new SemanticSearch()
                        .mentions(model, text, scope).stream()
                                .noneMatch(h -> h.kind() == SemanticSearch.Kind.METRIC)) {
            var metric =
                    limited.metric(focus).filter(m -> SemanticSearch.queryable(limited, m, scope));
            previous = null;
            if (metric.isPresent()) {
                text = metric.get().name() + " " + text;
            }
        }
        return new Result(Intent.QUERY, text, previous);
    }

    SessionEvent clarify(String sessionId, String original, ParseOutcome.Clarify c) {
        return clarify(sessionId, original, c, Turn.NEW, null);
    }

    SessionEvent clarify(
            String sessionId,
            String original,
            ParseOutcome.Clarify c,
            Turn turn,
            @Nullable Scope scope) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (scope != null && !c.options().isEmpty()) {
            var log = events.after(sessionId, 0);
            var model = semantics.current(scope);
            c = ClarificationOptions.progress(original, c, log, model, scope);
            payload.put("choiceScope", ChoiceReplay.catalog(model, scope));
            if (turn.previous() != null
                    && ("value".equals(c.kind())
                            || "replace".equals(c.kind()) && !original.equals(c.text()))) {
                var state = EditHistory.before(log, log.getLast().seq() + 1);
                if (state.last() != null) {
                    payload.put("resumeFrom", state.source());
                }
            }
        }
        payload.put("question", c.question());
        payload.put("kind", c.kind());
        payload.put("text", c.text());
        payload.put("original", original);
        payload.put("options", c.actions(original));
        var event = events.append(sessionId, EventType.CLARIFICATION, payload);
        if (c.recall() != null) {
            events.recordRecall(event, c.recall());
        }
        events.append(sessionId, EventType.TURN_DONE, Map.of("awaiting", "clarification"));
        return event;
    }

    void error(String sessionId, BiException e) {
        events.append(
                sessionId,
                EventType.ERROR,
                Map.of(
                        "code",
                        e.code().name(),
                        "message",
                        String.valueOf(e.getMessage()),
                        "details",
                        e.details()));
        events.append(sessionId, EventType.TURN_DONE, Map.of("error", true));
    }

    private @Nullable Result languageQuery(String sid, String text, Scope scope, Ask how) {
        if (languages.eligible(text, scope)
                && languageIntent(text)
                && !verified(text, scope)
                && router.mixed(text).isEmpty()) {
            var model = semantics.current(scope);
            var ctx = context(sid, scope, how);
            var turn = new Turn(ctx.previous(), null, ctx.lost());
            var reading =
                    languages.parse(
                            text,
                            DatasetLimits.limitTo(model, how.datasets()),
                            scope,
                            turn,
                            queries);
            // 启用大模型时不短路模型语义解析；未启用时若规则能保留全部门槛也交回原有路径。
            if (reading instanceof ParseOutcome.Clarify
                    && (parser.usesModel(scope, how.modelId())
                            || ConditionalQueries.required(text)
                                    && new RuleBasedQuestionParser(queries)
                                                    .parse(
                                                            text,
                                                            DatasetLimits.limitTo(
                                                                    model, how.datasets()),
                                                            scope,
                                                            turn)
                                            instanceof ParseOutcome.Understood known
                                    && ConditionalQueries.keepsLimits(text, known))) {
                return null;
            }
            if (reading != null) {
                events.routedVersion(model.version());
                events.append(sid, EventType.INTENT, Map.of("intent", Intent.QUERY.name()));
                return new Result(
                        Intent.QUERY, text, ctx.previous(), ctx.lost(), ctx.history(), reading);
            }
        }
        return null;
    }

    boolean rejectOutside(
            String sessionId,
            String message,
            ParseOutcome.Understood local,
            SemanticModel model,
            List<String> datasets) {
        var outside = DatasetLimits.outsideMetrics(local, model, datasets);
        if (outside.isEmpty()) {
            return false;
        }
        events.append(sessionId, EventType.OUT_OF_SCOPE, DatasetLimits.refusal(message, outside));
        events.append(sessionId, EventType.TURN_DONE, Map.of());
        return true;
    }

    void proposed(
            String sessionId,
            io.staffos.skill.Skill skill,
            io.staffos.agent.plan.TaskGraph graph,
            @Nullable QuestionFrame frame,
            boolean manual,
            boolean controlled,
            @Nullable String engine) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("planId", graph.id());
        if (engine != null) {
            payload.put("engine", engine);
        }
        if (controlled) {
            payload.put("adjustable", true);
        }
        payload.put("skill", skill.name());
        payload.put("description", skill.description());
        payload.put("nodes", graph.nodes());
        payload.put("requiresConfirmation", manual);
        payload.put("understood", frame == null ? List.of() : frame.understood());
        events.append(sessionId, EventType.PLAN_PROPOSED, payload);
        if (manual) {
            events.append(
                    sessionId,
                    EventType.TURN_DONE,
                    Map.of("awaiting", "plan", "planId", graph.id()));
        }
    }
}
