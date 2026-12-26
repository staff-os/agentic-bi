package io.staffos.agent;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.Lineage;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/** 追问在原查询上逐项修改，重新校验原授权与口径后才执行。 */
record ProjectionTurn(
        SessionEventStore events,
        QueryService queries,
        SemanticRepository semantics,
        Answers answers) {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern UNDO =
            Pattern.compile("^撤销(?:上一次|最近一次|上次|上一轮|刚才)(?:的)?(?:修改|调整|更改)[。？?]?$");
    private static final Pattern EDIT =
            Pattern.compile(
                    "^(?:改为|改成|换成|那|再)?(?:今天|昨天|本周|上周|本月|上月|上个月|同比|(?:和|与)?去年同期|按|只看|限定|排除|去掉|不含|只保留|筛选|再加|单笔|单条).*");

    boolean handle(SessionEvent user, String message, Scope scope, AgentService.Ask how) {
        if (how.fresh() || how.choice() != null) {
            return false;
        }
        String text = message.strip();
        int restore = EditLanguage.restore(text);
        boolean history = restore > 0 || UNDO.matcher(text).matches();
        boolean explicit = QueryEdits.explicit(text);
        if (!explicit && !history && !EDIT.matcher(text).matches()) {
            return false;
        }
        var previous = previous(user, text, restore);
        if (previous == null) {
            if (history || explicit && interrupted(user)) {
                clarify(user, text, 0);
                return true;
            }
            return false;
        }
        var body = JSON.valueToTree(previous.payload());
        var raw = body.path("query");
        if (!raw.path("metrics").isArray()) {
            return false;
        }
        var base = queries.parser().parse(raw);
        if (!accepts(text, body, base, history, explicit)) {
            return false;
        }
        var model = semantics.current(scope);
        var lineage = JSON.treeToValue(body.path("result").path("lineage"), Lineage.class);
        var next = edited(base, lineage, scope, how.datasets(), model, history, text);
        if (next == null || !sameDates(base, next, lineage, scope, model)) {
            clarify(user, text, previous.seq());
            return true;
        }
        respond(user, text, scope, model, previous, base, next, lineage);
        return true;
    }

    /** 原指标先完整核验，只有同一来源的明确指标编辑才允许改变口径列表。 */
    private @Nullable SemanticQuery edited(
            SemanticQuery base,
            @Nullable Lineage lineage,
            Scope scope,
            List<String> datasets,
            SemanticModel model,
            boolean history,
            String text) {
        SemanticQuery next = null;
        if (lineage != null
                && lineage.datasets().size() == 1
                && allowed(base, lineage, scope, datasets, model, false)) {
            var ds = model.dataset(lineage.datasets().getFirst()).orElse(null);
            if (ds != null) {
                next = history ? base : new QueryEdits(base, ds, model, queries, scope).apply(text);
            }
        }
        if (next == null || lineage == null) {
            return null;
        }
        boolean replaced = !base.metrics().equals(next.metrics()) && EditLanguage.replaceable(base);
        return allowed(next, lineage, scope, datasets, model, replaced) ? next : null;
    }

    /** 只沿着本会话中由服务端生成的修改关系回退一步，不能按客户端传入的序号读其他回答。 */
    private @Nullable SessionEvent previous(SessionEvent user, String text, int restore) {
        var event = prior(user, restore);
        if (event == null || !UNDO.matcher(text).matches()) {
            return event;
        }
        if (!(event.payload().get("editedFrom") instanceof Number parent)
                || parent.longValue() >= event.seq()) {
            return null;
        }
        return events.after(user.sessionId(), 0).stream()
                .filter(e -> e.seq() == parent.longValue() && e.type().equals(EventType.ANSWER))
                .findFirst()
                .orElse(null);
    }

    private static boolean accepts(
            String text,
            tools.jackson.databind.JsonNode body,
            SemanticQuery base,
            boolean history,
            boolean explicit) {
        // 旧回答里已提供的条件移除动作由原帧处理，其中可能包含排名、比率或数值门槛。
        for (var condition : body.path("conditions")) {
            if (text.equals(condition.path("remove").asString("")) && body.has("frame")) {
                return false;
            }
        }
        if (history || explicit) {
            return true;
        }
        // 与回答保存帧时使用相同的判定，包括只有行级字段比较、没有投影或派生列的查询。
        boolean full =
                base.needsFullCalculation()
                        || base.metrics().stream().anyMatch(m -> m.projection() != null);
        boolean grouped = text.matches("^(?:改为|改成)?按[^，,。？?]{1,25}?(?:分组|拆分|汇总)(?:呢)?[？?]?$");
        // 普通问数有完整帧时保留原解析器对别名、排名、阈值和明细的处理。
        boolean narrowed = !body.has("frame") && text.startsWith("只看");
        return (full
                        || body.has("editedFrom")
                        || grouped
                        || narrowed
                        || !body.has("frame") && !base.derived().isEmpty())
                && QueryEdits.command(text);
    }

    /** 上一轮修改没有形成新答案时，不能跨过该轮拿更早的筛选自动回答。 */
    private boolean interrupted(SessionEvent user) {
        for (var e : events.after(user.sessionId(), 0).reversed()) {
            if (e.seq() >= user.seq()) {
                continue;
            }
            if (e.type().equals(EventType.USER_MESSAGE) || e.type().equals(EventType.ANSWER)) {
                return false;
            }
            if (e.type().equals(EventType.CLARIFICATION)
                    || e.type().equals(EventType.ERROR)
                    || e.type().equals(EventType.DIALOGUE)) {
                return true;
            }
        }
        return false;
    }

    private void respond(
            SessionEvent user,
            String message,
            Scope scope,
            SemanticModel model,
            SessionEvent previous,
            SemanticQuery base,
            SemanticQuery next,
            Lineage lineage) {
        var session = user.sessionId();
        events.append(session, EventType.INTENT, Map.of("intent", "QUERY"));
        var hints = new ArrayList<String>();
        for (var m : next.metrics()) {
            if (m.projection() == null) {
                hints.add("指标：" + model.metric(m.metric()).orElseThrow().name());
            }
        }
        // 只有指标和公式都没变时，上一轮的计算说明才仍然适用。
        if (base.metrics().equals(next.metrics()) && base.derived().equals(next.derived())) {
            for (var hint : JSON.valueToTree(previous.payload()).path("understood")) {
                var value = hint.asString("");
                if (value.startsWith("计算：") || value.startsWith("合计：")) {
                    hints.add(value);
                }
            }
        }
        var result = queries.execute(next, scope);
        var dates = result.lineage().resolvedTime();
        if (dates != null) {
            hints.add("时间：" + dates.start() + " 至 " + dates.end());
        }
        var time = next.time();
        if (time != null && !time.compare().isEmpty()) {
            hints.add("对比：" + String.join("、", time.compare()));
        }
        for (var g : next.dimensions()) {
            hints.add("分组：" + model.dimension(g.dimension()).orElseThrow().name());
        }
        var conditions = next.filters();
        if (conditions != null) {
            hints.add("条件：" + describe(conditions, model, lineage.datasets().getFirst()));
        }
        if (next.orderBy().size() == 1) {
            hints.add(next.orderBy().getFirst().desc() ? "降序排列" : "升序排列");
        }
        if (next.limit() != null) {
            hints.add("最多返回 " + next.limit() + " 项");
        }
        var parsed =
                new ParseOutcome.Understood(next, QuestionFrame.fromQuery(next, hints), "rule");
        var payload = answers.answered(message, parsed, result, model, scope, null);
        payload.put("editedFrom", previous.seq());
        if (!parsed.frame().toQuery().equals(next)) {
            payload.remove("frame");
            payload.put("suggestions", List.of());
            payload.put("conditions", List.of());
            payload.put("standalone", message);
        }
        events.append(session, EventType.ANSWER, payload);
        events.append(session, EventType.TURN_DONE, Map.of());
    }

    private String describe(FilterNode node, SemanticModel model, String dataset) {
        if (node.comparesFields()) {
            return "按原有逐条比较条件筛选";
        }
        if (!node.isLeaf()) {
            var nodes = node.and() == null ? node.or() : node.and();
            if (nodes == null) {
                return "未知条件";
            }
            return "（"
                    + String.join(
                            node.and() == null ? " 或 " : " 且 ",
                            nodes.stream().map(n -> describe(n, model, dataset)).toList())
                    + "）";
        }
        var name =
                model.dimension(node.field())
                        .map(d -> d.name())
                        .orElseGet(() ->
                                model.dataset(dataset)
                                        .flatMap(d -> d.field(node.field()))
                                        .map(f -> f.description())
                                        .orElse("数值"));
        String op =
                switch (java.util.Objects.toString(node.op(), "")) {
                    case "eq", "in" -> "为";
                    case "ne", "not_in" -> "排除";
                    case "gt" -> "大于";
                    case "gte" -> "不低于";
                    case "lt" -> "小于";
                    case "lte" -> "不超过";
                    default -> node.op();
                };
        return name + op + node.value();
    }

    private boolean sameDates(
            SemanticQuery base,
            SemanticQuery next,
            Lineage lineage,
            Scope scope,
            SemanticModel model) {
        var original = base.time();
        var changed = next.time();
        var resolved = lineage.resolvedTime();
        if (resolved == null
                || original == null
                || changed == null
                || !java.util.Objects.equals(original.range(), changed.range())) {
            return true;
        }
        var current = queries.compile(next, model, scope).resolvedTime();
        return current != null
                && current.start().equals(resolved.start())
                && current.end().equals(resolved.end());
    }

    private void clarify(SessionEvent user, String text, long source) {
        var session = user.sessionId();
        events.append(session, EventType.INTENT, Map.of("intent", "QUERY"));
        events.append(
                session,
                EventType.CLARIFICATION,
                Map.of(
                        "kind",
                        "replace",
                        "text",
                        text,
                        "question",
                        "无法完整沿用原有口径，本轮修改未生效。请明确要修改的日期、分组和筛选条件，或重新提问。",
                        "options",
                        List.of(),
                        "editSource",
                        source));
        events.append(session, EventType.TURN_DONE, Map.of());
    }

    private @Nullable SessionEvent prior(SessionEvent user, int turn) {
        var all = events.after(user.sessionId(), 0);
        long source = 0;
        int index = 0;
        SessionEvent last = null;
        for (var event : all) {
            if (event.seq() >= user.seq()) {
                break;
            }
            if (event.type().equals(EventType.USER_MESSAGE)) {
                index++;
                source = 0;
                last = null;
            }
            if (event.type().equals(EventType.ANSWER)) {
                if (turn != 0 && index == turn) {
                    return event;
                }
                last = event;
            }
            if (event.type().equals(EventType.CLARIFICATION)
                    && event.payload().get("editSource") instanceof Number n) {
                source = n.longValue();
            }
        }
        if (turn != 0) {
            return null;
        }
        if (source > 0) {
            for (var event : all) {
                if (event.seq() == source && event.type().equals(EventType.ANSWER)) {
                    return event;
                }
            }
        }
        return last;
    }

    private boolean allowed(
            SemanticQuery query,
            Lineage lineage,
            Scope scope,
            List<String> datasets,
            SemanticModel model,
            boolean changedMetric) {
        if (lineage.unverified()
                || lineage.modelVersion() != model.version()
                || !queries.mayReplay(lineage, scope)
                || !datasets.isEmpty() && !datasets.containsAll(lineage.datasets())) {
            return false;
        }
        try {
            var next = queries.compile(query, model, scope);
            return (changedMetric || lineage.calibers().equals(next.calibers()))
                    && lineage.datasets().equals(next.datasets());
        } catch (BiException e) {
            return false;
        }
    }
}
