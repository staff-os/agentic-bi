package io.staffos.agent;

import io.staffos.agent.PlanRunner.PlanState;
import io.staffos.agent.SessionStore.Analysis;
import io.staffos.agent.SessionStore.RunState;
import io.staffos.agent.chart.AnswerWriter;
import io.staffos.agent.chart.ChartAdvisor;
import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.Alternatives;
import io.staffos.agent.nlq.FrameText;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Suggestions;
import io.staffos.agent.nlq.TableIntent;
import io.staffos.agent.nlq.Turn;
import io.staffos.agent.plan.PlanExecutor;
import io.staffos.agent.plan.PlanListener;
import io.staffos.agent.plan.Planner;
import io.staffos.agent.plan.TaskGraph;
import io.staffos.agent.plan.TaskNode;
import io.staffos.agent.route.Intent;
import io.staffos.agent.route.IntentRouter;
import io.staffos.agent.tool.Baseline;
import io.staffos.agent.tool.ToolOutput;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.result.QueryResult;
import io.staffos.review.AnalysisReport;
import io.staffos.review.ReviewAgent;
import io.staffos.review.ReviewResult;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.skill.Skill;
import io.staffos.skill.SkillRegistry;
import io.staffos.skill.SkillTier;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/** 问数直接执行归因计划，外部工具可以单独请求待确认的计划。执行和独立审查进度写入会话事件。 */
public final class AgentService {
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
  private final ReviewAgent reviewer;
  private final SessionEventStore events;
  private final SessionStore sessions;
  private final Clock clock;
  private final ChartAdvisor charts = new ChartAdvisor();
  private final AnswerWriter answers = new AnswerWriter();
  private final RuleBasedQuestionParser rules;
  private final Suggestions suggestions;
  private final Alternatives alternatives;
  private final Map<String, PlanState> plans = new ConcurrentHashMap<>();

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
    this.rules = new RuleBasedQuestionParser(queries::today);
    this.suggestions = new Suggestions(rules);
    this.alternatives = new Alternatives(rules);
    this.parser = parser;
    this.router = new IntentRouter(skills);
    this.dialogue = new Dialogue(semantics, parser, router, events);
    this.skills = skills;
    this.executor = executor;
    this.runner = new PlanRunner(semantics, queries, executor, reviewer, events, sessions);
    this.reviewer = reviewer;
    this.events = events;
    this.sessions = sessions;
    this.clock = clock;
  }

  public boolean isAttribution(String text) {
    return router.route(text) == Intent.ANALYSIS;
  }

  public Session createSession(Scope scope, String title) {
    Session s =
        new Session(Ids.newId("ses"), scope.tenant(), scope.userId(), title, clock.instant());
    sessions.save(s);
    return s;
  }

  /** The session if the caller owns it. */
  public Session session(String id, Scope scope) {
    Session s =
        sessions
            .find(id)
            .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "No session " + id));
    if (!s.owner().equals(scope.userId()) || !s.tenant().equals(scope.tenant())) {
      throw new BiException(
          ErrorCode.PERMISSION_DENIED, "Session " + id + " belongs to another user");
    }
    return s;
  }

  public List<Session> sessions(Scope scope) {
    return sessions.byOwner(scope.tenant(), scope.userId());
  }

  /** Renames or pins one of the caller's sessions. */
  public Session updateSession(
      String id, Scope scope, @Nullable String title, @Nullable Boolean pinned) {
    Session s = session(id, scope);
    if (title != null) {
      String t = title.strip();
      if (t.isEmpty()) {
        throw new BiException(ErrorCode.INVALID_QUERY, "会话标题不能为空");
      }
      s = s.withTitle(t);
    }
    if (pinned != null) {
      s = s.withPinned(pinned);
    }
    sessions.update(s);
    return s;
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

  /**
   * Handles one user message. A follow-up is understood against the session's latest answer unless
   * it is asked fresh; a clarification choice settles what was ambiguous.
   */
  public void ask(String sessionId, String message, Scope scope, Ask how) {
    ask(sessionId, message, scope, how, false);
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
    Turn.Choice choice = how.choice();
    Map<String, Object> said = new LinkedHashMap<>();
    said.put("text", message);
    if (!how.modelId().isBlank()) {
      said.put("modelId", how.modelId());
    }
    if (how.fresh()) {
      said.put("fresh", true);
    }
    if (choice != null) {
      said.put("choice", choice.label());
    }
    List<Map<String, String>> limited = limitedTo(how.datasets(), scope);
    if (!limited.isEmpty()) {
      said.put("datasets", limited);
    }
    SessionEvent user = events.append(sessionId, EventType.USER_MESSAGE, said);
    try {
      String text =
          choice != null && !"value".equals(choice.kind())
              ? Turn.rewrite(message, choice)
              : message;
      var result = dialogue.handle(sessionId, text, scope, how);
      if (result.intent() == Intent.QUERY) {
        answer(
            user,
            result.text(),
            scope,
            new Turn(result.previous(), choice),
            how.datasets(),
            how.modelId());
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
      error(sessionId, e);
    }
  }

  public SessionEvent visibleEvent(SessionEvent event, Scope scope) {
    return dialogue.visibleEvent(event, scope);
  }

  /**
   * The datasets a question is limited to, as {@code key} and {@code name}; refuses ones that do
   * not exist or that the user may not see.
   */
  public List<Map<String, String>> limitedTo(List<String> keys, Scope scope) {
    if (keys.size() > Ask.MAX_DATASETS) {
      throw new BiException(ErrorCode.INVALID_QUERY, "最多限定 " + Ask.MAX_DATASETS + " 个数据集");
    }
    SemanticModel model = semantics.current(scope);
    if (keys.isEmpty()) {
      return List.of();
    }
    // 与分析字段面板一致，只计算当前身份可见且存在默认口径的指标。
    var available = new java.util.HashSet<String>();
    for (var metric : model.metrics()) {
      String caliber = metric.defaultCaliber();
      if (caliber != null
          && model.caliber(caliber).isPresent()
          && SemanticSearch.queryable(model, metric, scope)) {
        List<String> dependencies = model.datasetsOf(metric.key());
        if (keys.containsAll(dependencies)) {
          available.addAll(dependencies);
        }
      }
    }
    List<Map<String, String>> out = new ArrayList<>();
    for (String key : keys) {
      var ds = model.dataset(key).orElse(null);
      if (ds == null || !SemanticSearch.visible(model, ds.domain(), scope)) {
        throw new BiException(ErrorCode.INVALID_QUERY, "数据集 " + key + " 不存在或你无权访问");
      }
      if (!available.contains(key)) {
        throw new BiException(
            ErrorCode.INVALID_QUERY, "「" + ds.name() + "」在当前范围内暂无可用指标，请切换数据集，或联系数据管理员检查指标配置和权限");
      }
      out.add(Map.of("key", ds.key(), "name", ds.name()));
    }
    return out;
  }

  private void answer(
      SessionEvent user,
      String message,
      Scope scope,
      Turn turn,
      List<String> datasets,
      String modelId) {
    String sessionId = user.sessionId();
    SemanticModel model = semantics.current(scope);
    SemanticModel limited = DatasetLimits.limitTo(model, datasets);
    ParseOutcome.Understood local =
        datasets.isEmpty() ? null : DatasetLimits.locally(rules, message, model, scope, turn);
    if (local != null) {
      List<String> outside = DatasetLimits.outsideMetrics(local, model, datasets);
      if (!outside.isEmpty()) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("text", "所选数据里没有「" + String.join("、", outside) + "」，可以取消限定后重问，或换一份数据。");
        p.put("question", message);
        p.put("metrics", outside);
        events.append(sessionId, EventType.OUT_OF_SCOPE, p);
        events.append(sessionId, EventType.TURN_DONE, Map.of());
        return;
      }
      // 限定后的模型不含这个维度，继续解析会把它当作没说过。
      if (DatasetLimits.unboundDimension(local, model, datasets) != null
          && !TableIntent.boundLocally(message, model, limited, scope, turn, datasets, local)) {
        offerAlternatives(sessionId, message, local, model, limited, scope);
        return;
      }
    }
    ParseOutcome outcome =
        TableIntent.parse(parser, message, limited, scope, turn, datasets, modelId, local);
    if (outcome instanceof ParseOutcome.Clarify c) {
      clarify(sessionId, message, c);
      return;
    }
    ParseOutcome.Understood u = (ParseOutcome.Understood) outcome;
    QueryResult r;
    try {
      r = queries.execute(u.query(), scope);
    } catch (BiException e) {
      if (e.code() == ErrorCode.AMBIGUOUS_FIELD) {
        clarify(sessionId, message, fromAmbiguity(e));
        return;
      }
      if (e.code() == ErrorCode.INCOMPATIBLE_GRAIN) {
        offerAlternatives(sessionId, message, u, model, limited, scope);
        return;
      }
      throw e;
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    boolean table = "table".equals(u.source()) || "table-model".equals(u.source());
    payload.put(
        "text",
        u.query().detailRows()
            ? "按原始记录返回 " + r.rowCount() + " 行明细，未合并相同值。"
            : answers.write(r, u.query(), queries, scope, !u.frame().thresholds().isEmpty())
                + Baseline.note(queries, u.query(), r, model, scope));
    payload.put("understood", u.frame().understood());
    payload.put("source", u.source());
    if (u.engine() != null) {
      payload.put("engine", u.engine());
    }
    payload.put("query", u.query());
    payload.put("result", withSqlVisibility(r, scope));
    payload.put("chart", charts.advise(r, u.query()));
    QuestionFrame frame = u.frame();
    // 明细和行级阈值无法沿用旧式聚合追问帧，避免重放时丢失条件。
    if (!table && !u.query().detailRows()) {
      payload.put("frame", frame.toMap());
    }
    payload.put("standalone", table ? message : FrameText.standalone(frame, model));
    payload.put("conditions", FrameText.conditions(frame, model));
    ParseOutcome.FollowUp followUp = u.followUp();
    if (followUp != null) {
      payload.put("followUp", followUp);
    }
    payload.put(
        "suggestions",
        table || u.query().detailRows()
            ? List.of()
            : suggestions.forAnswer(
                frame, model, scope, f -> planning.answerable(f, model, scope)));
    var answer = events.append(sessionId, EventType.ANSWER, payload);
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
    clarify(
        sessionId,
        message,
        alternatives.clarify(
            message, u, model, limited, scope, f -> planning.answerable(f, model, scope)));
  }

  private void clarify(String sessionId, String original, ParseOutcome.Clarify c) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("question", c.question());
    payload.put("kind", c.kind());
    payload.put("text", c.text());
    payload.put("original", original);
    payload.put("options", c.options());
    var event = events.append(sessionId, EventType.CLARIFICATION, payload);
    if (c.recall() != null) {
      events.recordRecall(event, c.recall());
    }
    events.append(sessionId, EventType.TURN_DONE, Map.of("awaiting", "clarification"));
  }

  private static ParseOutcome.Clarify fromAmbiguity(BiException e) {
    String field = String.valueOf(e.details().get("field"));
    List<ParseOutcome.Clarify.Option> options = new ArrayList<>();
    Object candidates = e.details().get("candidates");
    if (candidates instanceof List<?> list) {
      for (Object c : list) {
        if (c instanceof Map<?, ?> m) {
          String name = String.valueOf(m.get("name"));
          options.add(new ParseOutcome.Clarify.Option(name, name));
        }
      }
    }
    return new ParseOutcome.Clarify("「" + field + "」有多种含义，你指的是哪一个？", "replace", field, options);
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
    SemanticModel full = semantics.current(scope);
    ParseOutcome.Understood local =
        datasets.isEmpty() ? null : DatasetLimits.locally(rules, message, full, scope, Turn.NEW);
    if (local != null) {
      var outside = DatasetLimits.outsideMetrics(local, full, datasets);
      if (!outside.isEmpty()) {
        events.append(
            sessionId,
            EventType.OUT_OF_SCOPE,
            Map.of(
                "text",
                "所选数据里没有「" + String.join("、", outside) + "」，可以取消限定后重问，或换一份数据。",
                "question",
                message,
                "metrics",
                outside));
        events.append(sessionId, EventType.TURN_DONE, Map.of());
        return;
      }
      String unbound = DatasetLimits.unboundDimension(local, full, datasets);
      if (unbound != null) {
        throw new BiException(
            ErrorCode.INVALID_QUERY,
            "所选数据集没有「"
                + full.dimension(unbound).map(Dimension::name).orElse("请求的分组")
                + "」维度，请切换数据集或调整条件");
      }
    }
    SemanticModel model = DatasetLimits.limitTo(full, datasets);
    List<Skill> matched = skills.match(message, SkillTier.SCENARIO);
    String fallback = intent == Intent.REPORT ? "weekly-business-report" : "anomaly-attribution";
    Skill skill =
        matched.stream()
            .filter(s -> intent != Intent.ANALYSIS || s.name().equals("anomaly-attribution"))
            .findFirst()
            .orElseGet(() -> skills.skill(fallback).orElseThrow());
    QuestionFrame frame = null;
    ParseOutcome outcome =
        parser.parse(message, model, scope, new Turn(null, choice), modelId, true);
    if (outcome instanceof ParseOutcome.Understood u) {
      frame = u.frame();
      ParseOutcome.Clarify beyond =
          intent == Intent.ANALYSIS
              ? RuleBasedQuestionParser.beyondPlans(message, frame, queries.today())
              : null;
      if (beyond != null) {
        clarify(sessionId, message, beyond);
        return;
      }
    } else if (intent == Intent.ANALYSIS
        || outcome instanceof ParseOutcome.Clarify c && "value".equals(c.kind())) {
      clarify(sessionId, message, (ParseOutcome.Clarify) outcome);
      return;
    }
    Map<String, Object> vars = planning.variables(skill, frame, model, scope, Map.of());
    TaskGraph graph = planner.plan(skill, vars);
    boolean manual = preview || skill.requiresConfirmation();
    boolean controlled = !manual && skill.name().equals("anomaly-attribution");
    if (controlled) {
      var analysis =
          new Analysis(
              sessionId,
              message,
              java.util.Objects.requireNonNull(frame),
              datasets,
              dimensions(graph));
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
            sessionId, scope, graph, new ConcurrentHashMap<>(), filters, datasets, manual, asked);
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
          sessionId, EventType.TURN_DONE, Map.of("awaiting", "plan", "planId", graph.id()));
    } else {
      runner.run(st, controlled);
    }
  }

  private Analysis ownedAnalysis(String id, Scope scope) {
    Analysis analysis =
        sessions
            .analysis(id)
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
    var vars = planning.variables(skill, a.frame(), model, scope, Map.of("dimensions", selected));
    TaskGraph graph = planner.plan(skill, vars);
    String sid = a.sessionId();
    worker.execute(() -> {
      sessions.startAnalysis(
          graph.id(), new Analysis(sid, a.question(), a.frame(), a.datasets(), selected));
      events.append(
          sid,
          EventType.USER_MESSAGE,
          Map.of("text", a.question(), "datasets", limited, "reanalysisOf", id));
      events.append(sid, EventType.INTENT, Map.of("intent", Intent.ANALYSIS.name()));
      publishPlan(sid, skill, graph, scope, a.datasets(), a.frame(), false, true, null);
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
            planId, st.graph(), DatasetLimits.limitTo(semantics.current(scope), st.datasets()));
    PlanState accepted = st.confirmed(g);
    if (!sessions.claim(planId)) {
      throw notPending();
    }
    plans.put(planId, accepted);
    try {
      worker.execute(() -> {
        events.append(
            st.sessionId(), EventType.PLAN_CONFIRMED, Map.of("planId", planId, "nodes", g.nodes()));
        runner.run(accepted, false);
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
    if (params.containsKey("range") || params.containsKey("n")) {
      // 用户主动改了日期，原问题的时间不再适用；各步之间仍须一致。
      st = st.askedFor(null);
      plans.put(planId, st);
    }
    events.append(
        st.sessionId(),
        EventType.PLAN_CONFIRMED,
        Map.of("planId", planId, "edited", nodeId, "reset", reset, "nodes", st.graph().nodes()));
    runner.run(st, false);
  }

  private PlanState state(String planId, Scope scope) {
    PlanState st = plans.get(planId);
    if (st == null) {
      var p =
          sessions
              .proposal(planId)
              .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "No plan " + planId));
      st = PlanState.of(planId, p, scope);
    }
    session(st.sessionId(), scope);
    return st;
  }

  private static QueryResult withSqlVisibility(QueryResult r, Scope scope) {
    if (scope.hasRole("sql_explorer")) {
      return r;
    }
    return new QueryResult(
        r.status(),
        r.columns(),
        r.rows(),
        r.total(),
        r.rowCount(),
        r.truncated(),
        r.resultId(),
        r.lineage().withoutSqlParams(),
        r.warnings(),
        r.cached(),
        "",
        r.freshness());
  }

  /**
   * Runs a scenario skill end to end without a conversation; used by the scheduler. The plan is not
   * shown for confirmation, so only skills that do not require it may run this way.
   */
  public SkillRun runSkill(String skillName, Map<String, Object> variables, Scope scope) {
    Skill skill =
        skills
            .skill(skillName)
            .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "No skill " + skillName));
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
    executor.run(graph, outputs, scope, null, NO_OP);
    AnalysisReport report = PlanRunner.report(outputs);
    ReviewResult review = report == null ? null : reviewer.review(report);
    return new SkillRun(graph.id(), graph.nodes(), report, review);
  }

  private void error(String sessionId, BiException e) {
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

  private static final PlanListener NO_OP =
      new PlanListener() {
        @Override
        public void started(TaskNode node) {}

        @Override
        public void done(TaskNode node, ToolOutput output) {}

        @Override
        public void failed(TaskNode node, String error) {}

        @Override
        public void abandoned(List<String> nodeIds, String why) {}
      };
}
