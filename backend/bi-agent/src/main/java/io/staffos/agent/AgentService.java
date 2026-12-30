package io.staffos.agent;

import io.staffos.agent.PlanRunner.PlanState;
import io.staffos.agent.SessionStore.Analysis;
import io.staffos.agent.SessionStore.RunState;
import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.Alternatives;
import io.staffos.agent.nlq.EntityLookup;
import io.staffos.agent.nlq.MultilingualQueries;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionCheck;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Suggestions;
import io.staffos.agent.nlq.TableIntent;
import io.staffos.agent.nlq.Turn;
import io.staffos.agent.nlq.Unclear;
import io.staffos.agent.plan.PlanExecutor;
import io.staffos.agent.plan.Planner;
import io.staffos.agent.plan.TaskGraph;
import io.staffos.agent.route.Intent;
import io.staffos.agent.route.IntentPilot;
import io.staffos.agent.route.IntentRouter;
import io.staffos.agent.tool.ToolOutput;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.OperationContext;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.review.ReviewAgent;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.skill.Skill;
import io.staffos.skill.SkillRegistry;
import io.staffos.skill.SkillTier;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 问数直接执行归因计划，外部工具可以单独请求待确认的计划。执行和独立审查进度写入会话事件。 */
public final class AgentService {
    private static final Logger LOG = LoggerFactory.getLogger(AgentService.class);
    private final SemanticRepository semantics;
    private final QueryService queries;
    private final ReportPlanning planning;
    private final QuestionParser parser;
    private final IntentRouter router;
    private final Dialogue dialogue;
    private final SkillRegistry skills;
    private final Planner planner = new Planner();
    private final PlanExecutor executor;
    private final PlanRunner runner;
    private final Reviews reviews;
    private final SessionEventStore events;
    private final SessionStore sessions;
    private final Clock clock;
    private final RuleBasedQuestionParser rules;
    private final EntityLookup lookup;
    private final Answers answers;
    private final Alternatives alternatives;
    private final Map<String, PlanState> plans = new ConcurrentHashMap<>();
    private final QuestionGate activeQuestions = new QuestionGate();

    public record Ask(
            boolean fresh, Turn.@Nullable Choice choice, List<String> datasets, String modelId) {
        public Ask(boolean fresh, Turn.@Nullable Choice choice, List<String> datasets) {
            this(fresh, choice, datasets, "");
        }

        /** A plain message. */
        public static final Ask PLAIN = new Ask(false, null);

        /** Most datasets a question may be limited to. */
        public static final int MAX_DATASETS = 3;

        public Ask {
            datasets = datasets == null ? List.of() : List.copyOf(datasets);
        }

        public Ask(boolean fresh, Turn.@Nullable Choice choice) {
            this(fresh, choice, List.of());
        }
    }

    /** The intent router is built from the skill registry's meta skill. */
    @FunctionalInterface
    public interface GoalResponder {
        boolean answer(
                String session,
                String message,
                Scope scope,
                List<String> datasets,
                SessionEventStore events);
    }

    private volatile GoalResponder goals = (session, text, who, keys, store) -> false;
    private volatile @Nullable IntentPilot pilot;
    private volatile QuestionCheck checks = QuestionCheck.SHADOW;

    public void multilingual(java.util.function.Function<String, MultilingualQueries.Mode> mode) {
        dialogue.languages().configure(mode);
    }

    public void languageObserver(java.util.function.BiConsumer<String, String> observer) {
        dialogue.languages().observe(observer);
    }

    public void queryChecks(QuestionCheck.Mode mode, Consumer<QuestionCheck.Result> observer) {
        checks = new QuestionCheck(mode, observer);
    }

    public void useIntentPilot(IntentPilot intentPilot) {
        this.pilot = intentPilot;
    }

    public void goals(GoalResponder handler) {
        this.goals = handler;
    }

    private volatile RelationAdvice relations = (scope, datasets, question) -> "";

    private final DatasetPicker picker;
    private volatile @Nullable DatasetChoices choices;
    private volatile Consumer<Unclear> unclear = reason -> {};

    public AgentService(
            SemanticRepository semantics,
            QueryService queries,
            QuestionParser parser,
            SkillRegistry skills,
            PlanExecutor executor,
            ReviewAgent reviewer,
            SessionEventStore events,
            SessionStore sessions,
            Clock clock) {
        this.semantics = semantics;
        this.queries = queries;
        this.planning = new ReportPlanning(queries);
        this.rules = new RuleBasedQuestionParser(queries);
        this.picker = new DatasetPicker(queries);
        this.lookup = new EntityLookup(queries);
        this.answers = new Answers(queries, planning, new Suggestions(rules));
        this.alternatives = new Alternatives(rules);
        this.parser = parser;
        this.router = new IntentRouter(skills);
        this.dialogue = new Dialogue(semantics, parser, router, events, queries);
        this.skills = skills;
        this.executor = executor;
        this.reviews = new Reviews(reviewer);
        this.runner = new PlanRunner(semantics, queries, executor, reviews, events, sessions);
        this.events = events;
        this.sessions = sessions;
        this.clock = clock;
    }

    public void useAttributionGraph(AttributionGraph graph) {
        planning.use(graph);
    }

    /** 设置归因逻辑检查的模式。没有设置时参与审查。 */
    public void reviewing(Reviews.Mode mode, Reviews.Observer observer) {
        reviews.use(mode, observer);
    }

    /** 接入自动选数据集。没有接入时保持原来的反问。 */
    public void choosing(DatasetChoices.Control control) {
        this.choices = new DatasetChoices(picker, control);
    }

    /** 接入未回答原因的统计。只在限定一份数据时有原因码。 */
    public void counting(Consumer<Unclear> counter) {
        this.unclear = counter;
    }

    public boolean isAttribution(String text) {
        return router.route(text) == Intent.ANALYSIS;
    }

    public Session createSession(Scope scope, String title) {
        Session s =
                new Session(
                        Ids.newId("ses"), scope.tenant(), scope.userId(), title, clock.instant());
        sessions.save(s);
        return s;
    }

    /** The session if the caller owns it. */
    public Session session(String id, Scope scope) {
        return sessions.owned(id, scope);
    }

    public List<Session> sessions(Scope scope) {
        return sessions.byOwner(scope.tenant(), scope.userId());
    }

    /** Renames or pins one of the caller's sessions. */
    public Session updateSession(
            String id, Scope scope, @Nullable String title, @Nullable Boolean pinned) {
        return sessions.edit(id, scope, title, pinned);
    }

    /** Deletes one of the caller's sessions with its events. */
    public void deleteSession(String id, Scope scope) {
        session(id, scope);
        sessions.delete(id);
        plans.values().removeIf(p -> p.sessionId().equals(id));
        events.deleteSession(id);
    }

    /** Handles one user message; progress goes to the session's event log. */
    public void ask(String sessionId, String message, Scope scope) {
        ask(sessionId, message, scope, Ask.PLAIN);
    }

    public void ask(String sessionId, String message, Scope scope, Ask how) {
        ask(sessionId, message, scope, how, false);
    }

    /** 异步入口先核验会话归属并占位，实际执行时再次确认会话仍可用。 */
    public QuestionGate.Pending reserveAsk(String id, String text, Scope scope, Ask how) {
        session(id, scope);
        return activeQuestions.reserve(
                id,
                () -> {
                    session(id, scope);
                    processQuestion(id, text, scope, how, false);
                });
    }

    /** 供只生成计划的外部工具使用。 */
    public void proposeAttribution(String sessionId, String message, Scope scope) {
        if (!isAttribution(message)) {
            throw new BiException(ErrorCode.INVALID_QUERY, "请提供归因问题");
        }
        ask(sessionId, message, scope, Ask.PLAIN, true);
    }

    private void ask(String sessionId, String message, Scope scope, Ask how, boolean preview) {
        session(sessionId, scope);
        activeQuestions.run(
                sessionId, () -> processQuestion(sessionId, message, scope, how, preview));
    }

    private void processQuestion(
            String sessionId, String message, Scope scope, Ask how, boolean preview) {
        Turn.Choice choice = how.choice();
        if (choice == null && !EditIntent.question(message).equals(message)) {
            how = new Ask(true, null, how.datasets(), how.modelId());
        }
        SessionEvent user =
                dialogue.userMessage(
                        sessionId, message, how, limitedTo(how.datasets(), scope), scope);
        try {
            var replay = ChoiceReplay.resolve(user, message, scope, how, dialogue);
            if (replay == null) {
                return;
            }
            String text = replay.text();
            choice = replay.choice();
            var result =
                    dialogue.dispatch(
                            user, text, scope, how, preview, goals, answers, pilot, checks);
            if (result == null) {
                return;
            }
            if (result.reading() != null) {
                var model = semantics.current(scope);
                var turn = new Turn(result.previous(), null, result.lost());
                var limited = DatasetLimits.limitTo(model, how.datasets());
                respond(
                        user,
                        text,
                        scope,
                        turn,
                        result.reading(),
                        null,
                        model,
                        limited,
                        result.history());
            } else if (result.intent() == Intent.QUERY) {
                answer(
                        user,
                        result.text(),
                        scope,
                        new Turn(result.previous(), choice, choice == null && result.lost()),
                        how.datasets(),
                        how.modelId(),
                        result.history());
            } else if (result.intent() == Intent.REPORT || result.intent() == Intent.ANALYSIS) {
                propose(
                        sessionId,
                        text,
                        result.intent(),
                        scope,
                        how.datasets(),
                        choice,
                        how.modelId(),
                        preview);
            }
        } catch (BiException e) {
            dialogue.error(sessionId, e);
        } catch (RuntimeException e) {
            unexpected(sessionId, "ask", e);
        }
    }

    public SessionEvent visibleEvent(SessionEvent event, Scope scope) {
        return dialogue.visibleEvent(event, scope);
    }

    /** 返回限定数据集的键和名称，拒绝不存在或不可见的数据集。 */
    public List<Map<String, String>> limitedTo(List<String> keys, Scope scope) {
        return DatasetLimits.named(keys, semantics.current(scope), scope);
    }

    private void answer(
            SessionEvent user,
            String message,
            Scope scope,
            Turn turn,
            List<String> datasets,
            String modelId,
            @Nullable EditHistory loadedHistory) {
        String sessionId = user.sessionId();
        if (dialogue.rejectLostFollowUp(sessionId, message, turn, scope)) {
            return;
        }
        Turn.Choice choice = turn.choice();
        boolean chose = choice != null && DatasetChoices.KIND.equals(choice.kind());
        if (chose) {
            limitedTo(List.of(choice.value()), scope);
        }
        var entities = lookup.within(message, semantics.current(scope), datasets, scope, turn);
        ParseOutcome.Clarify which = entities.clarify();
        if (which != null) {
            dialogue.clarify(sessionId, message, which, Turn.NEW, scope);
            return;
        }
        SemanticModel model = entities.model();
        if (chose) {
            var picked =
                    choices == null ? null : choices.chosen(message, choice.value(), model, scope);
            ParseOutcome fits = picked == null ? null : picked.outcome();
            if (fits == null) {
                answer(user, message, scope, Turn.NEW, List.of(choice.value()), modelId, null);
            } else {
                respond(user, message, scope, turn, fits, picked, model, model, loadedHistory);
            }
            return;
        }
        SemanticModel limited = DatasetLimits.limitTo(model, datasets);
        ParseOutcome.Understood local =
                datasets.isEmpty()
                        ? null
                        : DatasetLimits.locally(rules, message, model, scope, turn);
        if (local != null) {
            List<String> outside = DatasetLimits.outsideMetrics(local, model, datasets);
            if (!outside.isEmpty()) {
                events.append(
                        sessionId, EventType.OUT_OF_SCOPE, DatasetLimits.refusal(message, outside));
                events.append(sessionId, EventType.TURN_DONE, Map.of());
                return;
            }
            // 限定后的模型不含这个维度，继续解析会把它当作没说过。
            if (DatasetLimits.unboundDimension(local, model, datasets) != null
                    && !TableIntent.boundLocally(
                            message, model, limited, scope, turn, datasets, local)) {
                var rebound = picker.localList(message, local, limited, scope, turn);
                if (rebound != null) {
                    respond(
                            user,
                            message,
                            scope,
                            turn,
                            rebound,
                            null,
                            model,
                            limited,
                            loadedHistory);
                    return;
                }
                offerAlternatives(sessionId, message, local, model, limited, scope);
                return;
            }
        }
        var outcome =
                TableIntent.parse(
                        parser, rules, message, limited, scope, turn, datasets, modelId, local);
        outcome = picker.pinned(message, outcome, model, scope, turn, datasets);
        outcome = picker.ambiguousMeasure(outcome, datasets, turn, message, limited);
        DatasetChoices.Reply picked =
                choices == null
                        ? null
                        : choices.consider(
                                sessionId, message, datasets, turn, outcome, model, scope);
        ParseOutcome settled = picked == null ? null : picked.outcome();
        var decision = settled == null ? outcome : settled;
        DatasetPicker.requireAccess(decision, message, limited, scope, turn, datasets);
        respond(user, message, scope, turn, decision, picked, model, limited, loadedHistory);
    }

    /** 反问，或取数并回答。 */
    private void respond(
            SessionEvent user,
            String message,
            Scope scope,
            Turn turn,
            ParseOutcome outcome,
            DatasetChoices.@Nullable Reply picked,
            SemanticModel model,
            SemanticModel limited,
            @Nullable EditHistory loadedHistory) {
        String sessionId = user.sessionId();
        outcome = picker.checked(message, outcome, limited, scope, turn, picked == null);
        if (outcome instanceof ParseOutcome.Clarify c) {
            if (c.reason() != null) {
                unclear.accept(c.reason());
            }
            var asked =
                    dialogue.clarify(
                            sessionId,
                            message,
                            relations.added(c, message, model, scope),
                            turn,
                            scope);
            if (picked != null) {
                choices.observe(asked, picked);
            }
            return;
        }
        var requested = (ParseOutcome.Understood) outcome;
        var u = OutputRequirements.metricOrder(message, requested, limited);
        long parent = 0;
        if (turn.previous() != null
                && u.followUp() != null
                && (parent = dialogue.followUpParent(user, scope, loadedHistory)) < 0) {
            dialogue.clarify(
                    sessionId,
                    message,
                    new ParseOutcome.Clarify(
                            "之前的口径或权限已变化，请重新说明指标、日期和条件。", "replace", message, List.of()));
            return;
        }
        if (!EditHistory.current(events, user)) {
            return;
        }
        var issue = checks.verifyTurn(queries, message, limited, scope, turn, u);
        if (issue != null) {
            dialogue.clarify(sessionId, message, issue);
            return;
        }
        QueryService.Answer r;
        try {
            r = queries.answer(u.query(), scope);
        } catch (BiException e) {
            if ("TIME_RANGE_REQUIRED".equals(e.details().get("reason"))) {
                dialogue.clarify(
                        sessionId,
                        message,
                        new ParseOutcome.Clarify(e.getMessage(), "revise", message, List.of()),
                        turn,
                        scope);
                return;
            }
            if (e.code() == ErrorCode.AMBIGUOUS_FIELD) {
                dialogue.clarify(sessionId, message, DatasetLimits.ambiguous(e));
                return;
            }
            if (e.code() == ErrorCode.INCOMPATIBLE_GRAIN) {
                // 展示列顺序只用于成功的查询。澄清沿用原始理解，保证可选改问与原来的口径一致。
                offerAlternatives(sessionId, message, requested, model, limited, scope);
                return;
            }
            throw e;
        }
        if (!EditHistory.current(events, user)) {
            return;
        }
        var payload = answers.answered(message, u, r, model, scope, picked);
        payload.put("replyTo", user.seq());
        if (parent > 0) {
            payload.put("editedFrom", parent);
        }
        var answer = events.append(sessionId, EventType.ANSWER, payload);
        if (picked != null) {
            choices.observe(answer, picked);
        }
        if (turn.choice() != null) {
            events.recordSelection(user, answer, turn.choice());
        }
        events.append(sessionId, EventType.TURN_DONE, Map.of());
    }

    /** 指标、分组和筛选不能组合时说明原因，并给出当前用户可以直接执行的完整改问。 */
    private void offerAlternatives(
            String sessionId,
            String message,
            ParseOutcome.Understood u,
            SemanticModel model,
            SemanticModel limited,
            Scope scope) {
        var c =
                alternatives.clarify(
                        message,
                        u,
                        model,
                        limited,
                        scope,
                        f -> planning.answerable(f, model, scope));
        c = ClarificationOptions.allowed(message, c, limited, scope, queries);
        dialogue.clarify(
                sessionId, message, relations.added(c, message, model, scope), Turn.NEW, scope);
    }

    /** 接入建模模块的关联建议。 */
    public void advise(RelationAdvice advice) {
        this.relations = advice;
    }

    private void propose(
            String sessionId,
            String message,
            Intent intent,
            Scope scope,
            List<String> datasets,
            Turn.@Nullable Choice choice,
            String modelId,
            boolean preview) {
        var entities = lookup.within(message, semantics.current(scope), datasets, scope, Turn.NEW);
        ParseOutcome.Clarify which = entities.clarify();
        if (which != null) {
            dialogue.clarify(sessionId, message, which, Turn.NEW, scope);
            return;
        }
        SemanticModel full = entities.model();
        SemanticModel model =
                DatasetLimits.forPlan(sessionId, message, scope, datasets, full, rules, events);
        if (model == null) {
            return;
        }
        List<Skill> matched = skills.match(message, SkillTier.SCENARIO);
        String fallback =
                intent == Intent.REPORT ? "weekly-business-report" : "anomaly-attribution";
        Skill skill =
                matched.stream()
                        .filter(s ->
                                intent != Intent.ANALYSIS || s.name().equals("anomaly-attribution"))
                        .findFirst()
                        .orElseGet(() -> skills.skill(fallback).orElseThrow());
        QuestionFrame frame = null;
        ParseOutcome outcome =
                parser.parse(message, model, scope, new Turn(null, choice), modelId, true);
        if (outcome instanceof ParseOutcome.Understood u) {
            var issue = checks.verify(queries, message, model, scope, null, u.query());
            if (issue != null) {
                dialogue.clarify(sessionId, message, issue);
                return;
            }
            frame = u.frame();
            if (intent == Intent.ANALYSIS) {
                RuleBasedQuestionParser.checkPlan(frame);
                if (frame.asked() == null) {
                    var period = ReportPlanning.analysisRange(frame);
                    var notes = new java.util.ArrayList<>(frame.understood());
                    notes.add(
                            "默认时间："
                                    + io.staffos.agent.nlq.FrameText.range(
                                            period.relative(), period.n())
                                    + "，按完整周期归因");
                    frame = frame.withPeriod(period).withUnderstood(notes);
                }
            }
        } else if (intent == Intent.ANALYSIS
                || outcome instanceof ParseOutcome.Clarify c && "value".equals(c.kind())) {
            var suggestion =
                    ClarificationOptions.prepare(
                            message,
                            (ParseOutcome.Clarify) outcome,
                            model,
                            scope,
                            Turn.NEW,
                            rules,
                            queries);
            dialogue.clarify(sessionId, message, suggestion, Turn.NEW, scope);
            return;
        }
        Map<String, Object> vars =
                planning.variables(
                        skill,
                        frame,
                        model,
                        scope,
                        Map.of("period", ReportPeriod.asked(message).key()));
        TaskGraph graph = planner.plan(skill, vars);
        boolean manual = preview || skill.requiresConfirmation();
        boolean controlled = !manual && skill.name().equals("anomaly-attribution");
        if (controlled) {
            var resolved = java.util.Objects.requireNonNull(frame);
            var analysis = new Analysis(sessionId, message, resolved, datasets, dimensions(graph));
            sessions.startAnalysis(graph.id(), analysis);
        }
        publishPlan(
                sessionId,
                skill,
                graph,
                scope,
                datasets,
                frame,
                manual,
                controlled,
                outcome instanceof ParseOutcome.Understood u ? u.engine() : null);
    }

    private static List<String> dimensions(TaskGraph graph) {
        return graph.nodes().stream()
                .filter(n -> n.tool().equals("dimension_drilldown"))
                .map(n -> (String) n.params().get("dimension"))
                .toList();
    }

    private void publishPlan(
            String sessionId,
            Skill skill,
            TaskGraph graph,
            Scope scope,
            List<String> datasets,
            @Nullable QuestionFrame frame,
            boolean manual,
            boolean controlled,
            @Nullable String engine) {
        FilterNode filters = frame == null ? null : frame.filterNode();
        TimeRange asked = frame == null ? null : frame.asked();
        PlanState st =
                new PlanState(
                        sessionId,
                        scope,
                        graph,
                        new ConcurrentHashMap<>(),
                        filters,
                        datasets,
                        manual,
                        asked);
        if (manual) {
            sessions.propose(
                    graph.id(),
                    new SessionStore.Proposal(
                            sessionId, graph.skill(), graph.nodes(), filters, datasets, asked));
        } else {
            plans.put(graph.id(), st);
        }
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
        } else {
            runner.run(st, controlled);
        }
    }

    private Analysis ownedAnalysis(String id, Scope scope) {
        Analysis analysis =
                sessions.analysis(id)
                        .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "找不到可调整的分析计划"));
        session(analysis.sessionId(), scope);
        return analysis;
    }

    public void stop(String id, Scope scope) {
        ownedAnalysis(id, scope);
        if (!sessions.transition(id, RunState.RUNNING, RunState.STOPPING)
                && sessions.runState(id) != RunState.STOPPING) {
            throw new BiException(ErrorCode.CONFLICT, "分析已经结束");
        }
    }

    public record PlanOptions(List<String> selected, List<Map<String, String>> choices) {}

    public PlanOptions planOptions(String id, Scope scope) {
        Analysis a = ownedAnalysis(id, scope);
        limitedTo(a.datasets(), scope);
        var model = DatasetLimits.limitTo(semantics.current(scope), a.datasets());
        return new PlanOptions(a.dimensions(), planning.choices(a.frame(), model, scope));
    }

    /** 复用解析后的条件和当前身份，不重新猜测原问题，也不修改原轮次。 */
    public String reanalyze(
            String id,
            @Nullable List<String> dimensions,
            Scope scope,
            java.util.concurrent.Executor worker) {
        Analysis a = ownedAnalysis(id, scope);
        RunState state = sessions.runState(id);
        if (state != RunState.FINISHED && state != RunState.STOPPED) {
            throw new BiException(ErrorCode.CONFLICT, "请先停止分析或等待执行结束");
        }
        var limited = limitedTo(a.datasets(), scope);
        var model = DatasetLimits.limitTo(semantics.current(scope), a.datasets());
        var skill = skills.skill("anomaly-attribution").orElseThrow();
        List<String> selected = dimensions == null ? a.dimensions() : List.copyOf(dimensions);
        if (selected.stream().distinct().count() != selected.size()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请勿重复选择维度");
        }
        var vars =
                planning.variables(skill, a.frame(), model, scope, Map.of("dimensions", selected));
        TaskGraph graph = planner.plan(skill, vars);
        String sid = a.sessionId();
        OperationContext.propagate(worker)
                .execute(() -> {
                    sessions.startAnalysis(
                            graph.id(),
                            new Analysis(sid, a.question(), a.frame(), a.datasets(), selected));
                    events.append(
                            sid,
                            EventType.USER_MESSAGE,
                            Map.of("text", a.question(), "datasets", limited, "reanalysisOf", id));
                    events.append(sid, EventType.INTENT, Map.of("intent", Intent.ANALYSIS.name()));
                    publishPlan(
                            sid, skill, graph, scope, a.datasets(), a.frame(), false, true, null);
                });
        return graph.id();
    }

    public Map<String, Object> reportVariables(Map<String, Object> options, Scope scope) {
        return planning.variables(
                skills.skill("weekly-business-report").orElseThrow(),
                null,
                semantics.current(scope),
                scope,
                options);
    }

    /** The current state of a plan. */
    public TaskGraph plan(String planId, Scope scope) {
        return state(planId, scope).graph();
    }

    /** Applies the user's edits and runs the plan. */
    public void confirm(String planId, PlanEdits edits, Scope scope) {
        confirm(planId, edits, scope, Runnable::run);
    }

    /** 在请求线程校验并原子领取计划，只有首次合法确认可以入队。 */
    public void confirm(
            String planId, PlanEdits edits, Scope scope, java.util.concurrent.Executor worker) {
        PlanState st = state(planId, scope);
        if (!st.awaitingConfirmation()) {
            throw notPending();
        }
        // 在副本上应用编辑，避免无效参数或并发提交影响原计划。
        limitedTo(st.datasets(), scope);
        TaskGraph g =
                edits.apply(
                        planId,
                        st.graph(),
                        DatasetLimits.limitTo(semantics.current(scope), st.datasets()));
        PlanState accepted = st.confirmed(g);
        if (!sessions.claim(planId)) {
            throw notPending();
        }
        plans.put(planId, accepted);
        try {
            OperationContext.propagate(worker)
                    .execute(() -> {
                        try {
                            events.append(
                                    st.sessionId(),
                                    EventType.PLAN_CONFIRMED,
                                    Map.of("planId", planId, "nodes", g.nodes()));
                            runner.run(accepted, false);
                        } catch (BiException e) {
                            dialogue.error(st.sessionId(), e);
                        } catch (RuntimeException e) {
                            unexpected(st.sessionId(), "confirm", e);
                        }
                    });
        } catch (java.util.concurrent.RejectedExecutionException ex) {
            plans.remove(planId, accepted);
            sessions.release(planId);
            throw ex;
        }
    }

    private static BiException notPending() {
        return new BiException(ErrorCode.CONFLICT, "该计划无需确认或已提交，请勿重复执行");
    }

    /** Changes a node's parameters and re-runs it and everything downstream. */
    public void edit(String planId, String nodeId, Map<String, Object> params, Scope scope) {
        PlanState st = state(planId, scope);
        if (st.awaitingConfirmation() || !st.graph().finished()) {
            throw new BiException(ErrorCode.CONFLICT, "请先等待计划执行结束再编辑");
        }
        if (params.containsKey("metric")
                && !params.get("metric").equals(st.graph().node(nodeId).params().get("metric"))) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "切换指标请重新生成分析计划");
        }
        List<String> reset = st.graph().edit(nodeId, params);
        reset.forEach(st.outputs()::remove);
        st.outputs().remove(nodeId);
        if (TaskGraph.PERIOD.stream().anyMatch(params::containsKey)) {
            // 用户主动改了日期，原问题的时间不再适用；各步之间仍须一致。
            st = st.askedFor(null);
            plans.put(planId, st);
        }
        events.append(
                st.sessionId(),
                EventType.PLAN_CONFIRMED,
                Map.of(
                        "planId",
                        planId,
                        "edited",
                        nodeId,
                        "reset",
                        reset,
                        "nodes",
                        st.graph().nodes()));
        try {
            runner.run(st, false);
        } catch (BiException e) {
            dialogue.error(st.sessionId(), e);
        } catch (RuntimeException e) {
            unexpected(st.sessionId(), "edit", e);
        }
    }

    private PlanState state(String planId, Scope scope) {
        PlanState st = plans.get(planId);
        if (st == null) {
            var p =
                    sessions.proposal(planId)
                            .orElseThrow(() ->
                                    new BiException(ErrorCode.NOT_FOUND, "No plan " + planId));
            st = PlanState.of(planId, p, scope);
        }
        session(st.sessionId(), scope);
        return st;
    }

    /** 调度器无会话运行场景，只允许无需确认的计划。 */
    public SkillRun runSkill(String skillName, Map<String, Object> variables, Scope scope) {
        Skill skill =
                skills.skill(skillName)
                        .orElseThrow(() ->
                                new BiException(ErrorCode.NOT_FOUND, "No skill " + skillName));
        if (skill.requiresConfirmation() || skillName.equals("anomaly-attribution")) {
            throw new BiException(ErrorCode.INVALID_QUERY, "该分析需要在会话中执行");
        }
        TaskGraph graph =
                planner.plan(
                        skill,
                        skillName.equals("weekly-business-report")
                                ? reportVariables(variables, scope)
                                : variables);
        Map<String, ToolOutput> outputs = new ConcurrentHashMap<>();
        executor.run(graph, outputs, scope, null, PlanRunner.SILENT);
        return runner.reviewSkill(graph, outputs, scope, skillName, variables);
    }

    /** 按告警规则归因，不经过会话；以 {@code scope} 的权限取数。 */
    public SkillRun attribute(
            String metric,
            String range,
            String compare,
            Map<String, List<String>> where,
            Scope scope) {
        return new UnattendedAttribution(semantics, queries, planning, skills, executor, reviews)
                .run(metric, range, compare, where, scope);
    }

    private void unexpected(String sessionId, String action, RuntimeException e) {
        LOG.error("问数任务失败，阶段 {}，错误类型 {}", action, e.getClass().getSimpleName());
        dialogue.error(sessionId, new BiException(ErrorCode.INTERNAL, "处理请求时发生内部错误，请稍后重试", e));
    }
}
