package io.staffos.agent;

import io.staffos.agent.AgentService.Ask;
import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.route.Intent;
import io.staffos.agent.route.IntentRouter;
import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 会话分流只结束非取数轮次。混合请求先解释口径，再交由原有问数引擎完成。 */
record Dialogue(
    SemanticRepository semantics,
    QuestionParser parser,
    IntentRouter router,
    SessionEventStore events) {
  record Result(Intent intent, String text, @Nullable QuestionFrame previous) {}

  /** 分别保留最近的分析条件和用户在目录中明确了解的对象，寒暄不重置任何一项。 */
  private record Context(@Nullable QuestionFrame previous, String metric, String dataset) {}

  private Context context(String sessionId, Scope scope, boolean fresh) {
    if (fresh) {
      return new Context(null, "", "");
    }
    var all = events.after(sessionId, 0);
    String metric = "";
    String dataset = "";
    boolean focused = false;
    for (int i = all.size() - 1; i >= 0; i--) {
      var event = all.get(i);
      var p = event.payload();
      if (EventType.ANSWER.equals(event.type())) {
        var frame = QuestionFrame.fromMap(p.get("frame"));
        return new Context(frame, metric, dataset);
      }
      if (!focused
          && EventType.DIALOGUE.equals(event.type())
          && (p.containsKey("metric") || p.containsKey("dataset"))) {
        focused = true;
        if (visibleEvent(event, scope).payload().containsKey("catalogVersion")) {
          metric = p.getOrDefault("metric", "").toString();
          dataset = p.getOrDefault("dataset", "").toString();
        }
      }
      if (EventType.USER_MESSAGE.equals(event.type()) && Boolean.TRUE.equals(p.get("fresh"))) {
        break;
      }
    }
    return new Context(null, metric, dataset);
  }

  /** 回放时按当前权限校验目录快照，避免撤权后从旧卡片读取业务定义。 */
  public SessionEvent visibleEvent(SessionEvent e, Scope scope) {
    if (EventType.DIALOGUE.equals(e.type())
        && e.payload().containsKey("visibility")
        && (!scope.permissionFingerprint().equals(e.payload().get("visibility"))
            || !String.valueOf(semantics.current(scope).version())
                .equals(e.payload().get("catalogVersion")))) {
      return new SessionEvent(
          e.sessionId(), e.seq(), e.type(), Map.of("text", "数据目录或权限已更新，请重新提问。"), e.at());
    }
    return e;
  }

  private Intent classify(String text, SemanticModel model, Scope scope, Ask how) {
    if (how.choice() != null) {
      return router.dataRoute(text);
    }
    Intent intent = router.route(text);
    if (intent == Intent.ANALYSIS
        && !IntentRouter.dataCue(text)
        && new SemanticSearch().mentions(model, text, scope).isEmpty()
        && !text.matches(".*(销售|交易|库存|订单|转化|价格|收入|经营|业绩|退款|成本|销量|数据|指标|归因|异常).*")) {
      return Intent.UNKNOWN;
    }
    if (intent != Intent.QUERY || IntentRouter.dataCue(text)) {
      return intent;
    }
    if (!new SemanticSearch().mentions(model, text, scope).isEmpty()
        || model.verifiedQueries(scope.tenant()).stream()
            .anyMatch(v -> v.question().equalsIgnoreCase(text.strip()))) {
      return Intent.QUERY;
    }
    try {
      var predicted = parser.classify(text, scope, how.modelId());
      if (predicted == Intent.CHAT
          || predicted == Intent.HELP
          || predicted == Intent.METADATA
          || predicted == Intent.DISCOVERY) {
        return predicted;
      }
    } catch (RuntimeException ignored) {
      // 模型不可用或返回非约定标签时，继续使用本地引导，禁止自动执行模型给出的指令。
    }
    if (text.matches(".*(了解|业务|关注|关心|想知道|研究|从哪|销售|经营).*")) {
      return Intent.DISCOVERY;
    }
    return Intent.UNKNOWN;
  }

  Result handle(String sid, String text, Scope scope, Ask how) {
    var model = semantics.current(scope);

    var parts = how.choice() == null ? router.mixed(text).orElse(null) : null;
    Intent intent = parts == null ? classify(text, model, scope, how) : Intent.METADATA;
    events.append(
        sid,
        EventType.INTENT,
        parts == null
            ? Map.of("intent", intent.name())
            : Map.of("intent", intent.name(), "next", "QUERY"));
    if (intent == Intent.ANALYSIS || intent == Intent.REPORT) {
      return new Result(intent, text, null);
    }
    if (intent == Intent.CHAT) {
      events.append(sid, EventType.DIALOGUE, ConversationCatalog.chat(text));
      events.append(sid, EventType.TURN_DONE, Map.of());
      return new Result(intent, text, null);
    }
    var context = context(sid, scope, how.fresh());
    var previous = context.previous();
    String focus = context.metric();
    if (intent == Intent.QUERY && focus.isBlank()) {
      return new Result(intent, text, previous);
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
      var metric = limited.metric(focus).filter(m -> SemanticSearch.queryable(limited, m, scope));
      previous = null;
      if (metric.isPresent()) {
        text = metric.get().name() + " " + text;
      }
    }
    return new Result(Intent.QUERY, text, previous);
  }
}
