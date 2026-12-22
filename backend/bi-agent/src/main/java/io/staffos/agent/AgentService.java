package io.staffos.agent;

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
import io.staffos.agent.nlq.Turn;
import io.staffos.agent.plan.NodeStatus;
import io.staffos.agent.plan.PlanExecutor;
import io.staffos.agent.plan.PlanListener;
import io.staffos.agent.plan.Planner;
import io.staffos.agent.plan.TaskGraph;
import io.staffos.agent.plan.TaskNode;
import io.staffos.agent.route.Intent;
import io.staffos.agent.route.IntentRouter;
import io.staffos.agent.tool.ToolOutput;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.result.Lineage;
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

/**
 * The analysis agent's host: routes each message, answers simple questions on the fast path, and
 * for analysis builds a plan from a scenario skill, waits for the user to confirm or edit it, runs
 * it as a DAG, and has the report reviewed in isolation before showing it. Every step is written to
 * the session's event log, which clients stream and replay.
 */
public final class AgentService {
  private final SemanticRepository semantics;
  private final QueryService queries;
  private final ReportPlanning planning;
  private final QuestionParser parser;
  private final IntentRouter router;
  private final SkillRegistry skills;
  private final Planner planner = new Planner();
  private final PlanExecutor executor;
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

  /** A plan and what it runs with. */
  private record PlanState(
      String sessionId,
      Scope scope,
      TaskGraph graph,
      Map<String, ToolOutput> outputs,
      @Nullable FilterNode filters,
      List<String> datasets,
      boolean awaitingConfirmation) {}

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
    this.skills = skills;
    this.executor = executor;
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
    events.append(sessionId, EventType.USER_MESSAGE, said);
    try {
      String text =
          choice != null && !"value".equals(choice.kind())
              ? Turn.rewrite(message, choice)
              : message;
      Intent intent = router.route(text);
      events.append(sessionId, EventType.INTENT, Map.of("intent", intent.name()));
      if (intent == Intent.QUERY) {
        QuestionFrame previous = how.fresh() ? null : latestFrame(sessionId);
        answer(sessionId, text, scope, new Turn(previous, choice), how.datasets(), how.modelId());
      } else {
        propose(sessionId, text, intent, scope, how.datasets(), choice, how.modelId());
      }
    } catch (BiException e) {
      error(sessionId, e);
    }
  }

  /** The frame of the session's latest answer, the context of a follow-up. */
  private @Nullable QuestionFrame latestFrame(String sessionId) {
    List<SessionEvent> all = events.after(sessionId, 0);
    for (int i = all.size() - 1; i >= 0; i--) {
      SessionEvent e = all.get(i);
      if (EventType.ANSWER.equals(e.type())) {
        return QuestionFrame.fromMap(e.payload().get("frame"));
      }
    }
    return null;
  }

  /**
   * The datasets a question is limited to, as {@code key} and {@code name}; refuses ones that do
   * not exist or that the user may not see.
   */
  public List<Map<String, String>> limitedTo(List<String> keys, Scope scope) {
    if (keys.size() > Ask.MAX_DATASETS) {
      throw new BiException(ErrorCode.INVALID_QUERY, "最多限定 " + Ask.MAX_DATASETS + " 个数据集");
    }
    SemanticModel model = semantics.current(scope.tenant());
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
      String sessionId,
      String message,
      Scope scope,
      Turn turn,
      List<String> datasets,
      String modelId) {
    SemanticModel model = semantics.current(scope.tenant());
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
        p.put("modelVersion", model.version());
        events.append(sessionId, EventType.OUT_OF_SCOPE, p);
        events.append(sessionId, EventType.TURN_DONE, Map.of());
        return;
      }
      // 限定后的模型不含这个维度，继续解析会把它当作没说过。
      if (DatasetLimits.unboundDimension(local, model, datasets) != null) {
        offerAlternatives(sessionId, message, local, model, limited, scope);
        return;
      }
    }
    ParseOutcome outcome = parser.parse(message, limited, scope, turn, modelId, false);
    if (outcome instanceof ParseOutcome.Clarify c) {
      clarify(sessionId, message, c, model.version());
      return;
    }
    ParseOutcome.Understood u = (ParseOutcome.Understood) outcome;
    QueryResult r;
    try {
      r = queries.execute(u.query(), scope);
    } catch (BiException e) {
      if (e.code() == ErrorCode.AMBIGUOUS_FIELD) {
        clarify(sessionId, message, fromAmbiguity(e), model.version());
        return;
      }
      if (e.code() == ErrorCode.INCOMPATIBLE_GRAIN) {
        offerAlternatives(sessionId, message, u, model, limited, scope);
        return;
      }
      if (e.code() == ErrorCode.USAGE_BLOCKED) {
        clarify(
            sessionId,
            message,
            alternatives.without(
                message, u.frame(), model, scope, e, f -> planning.answerable(f, model, scope)),
            model.version());
        return;
      }
      throw e;
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("text", answers.write(r, queries, scope, !u.frame().thresholds().isEmpty()));
    payload.put("understood", u.frame().understood());
    payload.put("source", u.source());
    if (u.engine() != null) {
      payload.put("engine", u.engine());
    }
    payload.put("query", u.query());
    payload.put("modelVersion", r.lineage().modelVersion());
    payload.put("result", withSqlVisibility(r, scope));
    payload.put("chart", charts.advise(r));
    QuestionFrame frame = u.frame();
    payload.put("frame", frame.toMap());
    payload.put("standalone", FrameText.standalone(frame, model));
    payload.put("conditions", FrameText.conditions(frame, model));
    ParseOutcome.FollowUp followUp = u.followUp();
    if (followUp != null) {
      payload.put("followUp", followUp);
    }
    payload.put(
        "suggestions",
        suggestions.forAnswer(frame, model, scope, f -> planning.answerable(f, model, scope)));
    events.append(sessionId, EventType.ANSWER, payload);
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
            message, u, model, limited, scope, f -> planning.answerable(f, model, scope)),
        model.version());
  }

  private void clarify(String sessionId, String original, ParseOutcome.Clarify c, long version) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("question", c.question());
    payload.put("kind", c.kind());
    payload.put("text", c.text());
    payload.put("original", original);
    payload.put("options", c.options());
    if (c.unrecognized() != null) {
      payload.put("unrecognized", c.unrecognized());
    }
    payload.put("modelVersion", version);
    events.append(sessionId, EventType.CLARIFICATION, payload);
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
      String modelId) {
    SemanticModel full = semantics.current(scope.tenant());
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
                outside,
                "modelVersion",
                full.version()));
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
            .filter(s -> intent != Intent.ANALYSIS || s.requiresConfirmation())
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
        clarify(sessionId, message, beyond, full.version());
        return;
      }
    } else if (intent == Intent.ANALYSIS
        || outcome instanceof ParseOutcome.Clarify c && "value".equals(c.kind())) {
      clarify(sessionId, message, (ParseOutcome.Clarify) outcome, full.version());
      return;
    }
    Map<String, Object> vars = planning.variables(skill, frame, model, scope, Map.of());
    FilterNode filters = frame == null ? null : frame.filterNode();
    TaskGraph graph = planner.plan(skill, vars);
    if (skill.requiresConfirmation()) {
      sessions.propose(
          graph.id(),
          new SessionStore.Proposal(sessionId, graph.skill(), graph.nodes(), filters, datasets));
    } else {
      plans.put(
          graph.id(),
          new PlanState(
              sessionId, scope, graph, new ConcurrentHashMap<>(), filters, datasets, false));
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("planId", graph.id());
    if (outcome instanceof ParseOutcome.Understood u && u.engine() != null) {
      payload.put("engine", u.engine());
    }
    payload.put("skill", skill.name());
    payload.put("description", skill.description());
    payload.put("nodes", graph.nodes());
    payload.put("requiresConfirmation", skill.requiresConfirmation());
    payload.put("understood", frame == null ? List.of() : frame.understood());
    events.append(sessionId, EventType.PLAN_PROPOSED, payload);
    if (skill.requiresConfirmation()) {
      events.append(
          sessionId, EventType.TURN_DONE, Map.of("awaiting", "plan", "planId", graph.id()));
    } else {
      run(graph.id());
    }
  }

  public Map<String, Object> reportVariables(Map<String, Object> options, Scope scope) {
    return planning.variables(
        skills.skill("weekly-business-report").orElseThrow(),
        null,
        semantics.current(scope.tenant()),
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
            DatasetLimits.limitTo(semantics.current(scope.tenant()), st.datasets()));
    PlanState accepted =
        new PlanState(
            st.sessionId(), st.scope(), g, st.outputs(), st.filters(), st.datasets(), false);
    if (!sessions.claim(planId)) {
      throw notPending();
    }
    plans.put(planId, accepted);
    try {
      worker.execute(() -> {
        events.append(
            st.sessionId(), EventType.PLAN_CONFIRMED, Map.of("planId", planId, "nodes", g.nodes()));
        run(planId);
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
    events.append(
        st.sessionId(),
        EventType.PLAN_CONFIRMED,
        Map.of("planId", planId, "edited", nodeId, "reset", reset, "nodes", st.graph().nodes()));
    run(planId);
  }

  private PlanState state(String planId, Scope scope) {
    PlanState st = plans.get(planId);
    if (st == null) {
      var p =
          sessions
              .proposal(planId)
              .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "No plan " + planId));
      st =
          new PlanState(
              p.sessionId(),
              scope,
              new TaskGraph(planId, p.skill(), p.nodes()),
              new ConcurrentHashMap<>(),
              p.filters(),
              p.datasets(),
              true);
    }
    session(st.sessionId(), scope);
    return st;
  }

  private void run(String planId) {
    PlanState st = plans.get(planId);
    String sid = st.sessionId();
    if (!st.datasets().isEmpty()) {
      var model = semantics.current();
      for (var node : st.graph().nodes()) {
        if (node.params().get("metric") instanceof String metric
            && (model.metric(metric).isEmpty()
                || !st.datasets().containsAll(model.datasetsOf(metric)))) {
          throw new BiException(ErrorCode.INVALID_QUERY, "指标已不属于限定数据，请重新提问");
        }
      }
    }
    executor.run(
        st.graph(), st.outputs(), st.scope(), st.filters(), listener(sid, planId, st.scope()));
    AnalysisReport report = report(st.outputs());
    if (report != null) {
      ReviewResult review = reviewer.review(report);
      Map<String, Object> reportPayload = new LinkedHashMap<>();
      reportPayload.put("planId", planId);
      reportPayload.put("report", report);
      reportPayload.put("accessVersion", st.scope().permissionFingerprint());
      reportPayload.put("modelVersion", semantics.current().version());
      List<Map<String, Object>> steps = stepLineages(st.graph(), st.outputs(), st.scope());
      if (!steps.isEmpty()) {
        reportPayload.put("stepLineages", steps);
      }
      events.append(sid, EventType.REPORT, reportPayload);
      events.append(sid, EventType.REVIEW, Map.of("planId", planId, "review", review));
    } else {
      String why =
          st.graph().nodes().stream()
              .filter(n -> n.status() == NodeStatus.DONE && n.summary() != null)
              .map(TaskNode::summary)
              .reduce((a, b) -> b)
              .orElse("计划没有完成");
      events.append(sid, EventType.ANSWER, Map.of("text", why, "planId", planId));
    }
    events.append(sid, EventType.TURN_DONE, Map.of("planId", planId));
  }

  private static QueryResult withSqlVisibility(QueryResult r, Scope scope) {
    return scope.hasRole("sql_explorer") ? r : r.withoutSql();
  }

  private static List<Map<String, Object>> stepLineages(
      TaskGraph graph, Map<String, ToolOutput> outputs, Scope scope) {
    boolean canSeeSql = scope.hasRole("sql_explorer");
    List<Map<String, Object>> steps = new ArrayList<>();
    for (TaskNode node : graph.nodes()) {
      ToolOutput out = outputs.get(node.id());
      if (out == null || !(out.data().get("lineage") instanceof Lineage lin)) {
        continue;
      }
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("nodeId", node.id());
      entry.put("title", node.title());
      entry.put("tool", node.tool());
      entry.put("lineage", canSeeSql ? lin : lin.withoutSqlParams());
      if (canSeeSql && out.data().get("sql") instanceof String sql && !sql.isBlank()) {
        entry.put("sql", sql);
      }
      if (out.data().get("freshness") instanceof List<?> fresh && !fresh.isEmpty()) {
        entry.put("freshness", fresh);
      }
      steps.add(entry);
    }
    return steps;
  }

  private static @Nullable AnalysisReport report(Map<String, ToolOutput> outputs) {
    for (ToolOutput o : outputs.values()) {
      if (o.data().get("report") instanceof AnalysisReport r) {
        return r;
      }
    }
    return null;
  }

  private PlanListener listener(String sid, String planId, Scope scope) {
    boolean canSeeSql = scope.hasRole("sql_explorer");
    return new PlanListener() {
      @Override
      public void started(TaskNode node) {
        events.append(
            sid,
            EventType.NODE_STARTED,
            Map.of("planId", planId, "node", node.id(), "title", node.title()));
      }

      @Override
      public void done(TaskNode node, ToolOutput output) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("planId", planId);
        payload.put("node", node.id());
        payload.put("title", node.title());
        payload.put("tool", node.tool());
        payload.put("summary", output.summary());
        if (output.evidence() != null) {
          payload.put("evidence", output.evidence());
        }
        if (output.data().get("lineage") instanceof Lineage lin) {
          payload.put("lineage", canSeeSql ? lin : lin.withoutSqlParams());
          if (canSeeSql && output.data().get("sql") instanceof String sql && !sql.isBlank()) {
            payload.put("sql", sql);
          }
          if (output.data().get("freshness") instanceof List<?> fresh && !fresh.isEmpty()) {
            payload.put("freshness", fresh);
          }
        }
        events.append(sid, EventType.NODE_DONE, payload);
      }

      @Override
      public void failed(TaskNode node, String error) {
        events.append(
            sid,
            EventType.NODE_FAILED,
            Map.of("planId", planId, "node", node.id(), "error", error));
      }

      @Override
      public void abandoned(List<String> nodeIds, String why) {
        events.append(
            sid, EventType.NODE_ABANDONED, Map.of("planId", planId, "nodes", nodeIds, "why", why));
      }
    };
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
    if (skill.requiresConfirmation()) {
      throw new BiException(
          ErrorCode.INVALID_QUERY, skillName + " needs a person to confirm its plan");
    }
    TaskGraph graph =
        planner.plan(
            skill,
            skillName.equals("weekly-business-report")
                ? reportVariables(variables, scope)
                : variables);
    Map<String, ToolOutput> outputs = new ConcurrentHashMap<>();
    executor.run(graph, outputs, scope, null, NO_OP);
    AnalysisReport report = report(outputs);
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
            e.details(),
            "modelVersion",
            semantics.current().version()));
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
