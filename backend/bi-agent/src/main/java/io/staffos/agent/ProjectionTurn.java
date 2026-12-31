package io.staffos.agent;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QueryRequirements;
import io.staffos.agent.nlq.QuestionCheck;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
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
        Answers answers,
        QuestionCheck checks) {
    private static final Vocabulary LEXICON = Vocabulary.of("edit");

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern UNDO_DATE =
            Pattern.compile(
                    "^(?:撤销|撤回|还原)(?:上一次|上次|刚才|上一轮)?的?(?:日期|时间|时段)(?:的)?(?:修改|变更|调整|更改)[。？?]?$");
    private static final Pattern UNDO_GROUP =
            Pattern.compile(
                    "^(?:撤销|撤回|还原)(?:上一次|上次|刚才|上一轮)?的?(?:分组|维度)(?:的)?(?:修改|变更|调整|更改)[。？?]?$");
    private static final Pattern UNDO =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:撤销|撤回|回退)(?:(?:{{previous.step}})(?:的)?(?:修改|调整|更改)?|一步)?[。？?]?$"));
    private static final Pattern DISCARD =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:取消|放弃|撤回|忽略|丢弃)(?:{{previous.reference}})?的?(?:修改|编辑|变更|调整|请求)[。？?]?$"));
    private static final Pattern RESTART =
            Pattern.compile(
                    "^(?:(?:放弃|取消|忽略)(?:未生效|上次|刚才|上一轮|未确认)的?(?:修改|编辑|调整)|(?:按|基于|沿用|回到)(?:最后|上)一次成功的?(?:结果|查询|范围|条件)(?:继续)?|重新(?:说明|提交)(?:全部|完整)?修改)[，,：:](.+)$");
    private static final Pattern EDIT =
            Pattern.compile(
                    LEXICON.expand(
                            "^(?:改为|改成|换成|那|再)?(?:{{previous.period}}|(?:和|与)?去年同期|{{previous.scope}}).*"));

    boolean handle(SessionEvent user, String message, Scope scope, AgentService.Ask how) {
        return handle(user, message, scope, how, false);
    }

    boolean handle(
            SessionEvent user,
            String message,
            Scope scope,
            AgentService.Ask how,
            boolean allowModelFallback) {
        if (how.fresh() || EditIntent.explanation(message)) {
            return false;
        }
        String text = message.strip();
        var state = EditHistory.before(events, user);
        boolean undo = undo(text);
        var pending = state.pending();
        if (how.choice() != null) {
            return handleChoiceTurn(user, text, state, pending);
        }
        if (pending != null && (undo || DISCARD.matcher(text).matches())) {
            discard(user, state, scope, how.datasets());
            return true;
        }
        var restart = RESTART.matcher(text);
        boolean confirmed = restart.matches() || EditIntent.restatesFilter(state, text);
        if (restart.matches()) {
            text = restart.group(1).strip();
        }
        int restore = EditLanguage.restore(text);
        boolean history = restore > 0 || undo;
        boolean explicit = confirmed || requested(state, text, scope);
        if (blocked(state, text, confirmed, history, explicit)) {
            clarify(user, text, state.source());
            return true;
        }
        if (!explicit && !history && !EDIT.matcher(text).matches()) {
            return false;
        }
        var previous = state.previous(restore, undo);
        if (previous == null) {
            return clarifyMissingPrevious(user, text, state, history || confirmed);
        }
        boolean fallback = canFallbackToModel(allowModelFallback, history, confirmed, pending);
        return apply(
                user,
                text,
                scope,
                how,
                previous,
                state,
                new ApplyFlags(history, explicit, undo, fallback));
    }

    private boolean handleChoiceTurn(
            SessionEvent user, String text, EditHistory state, @Nullable SessionEvent pending) {
        if (pending != null && pending.payload().containsKey("editSource")) {
            clarify(user, text, state.source());
            return true;
        }
        return false;
    }

    private boolean clarifyMissingPrevious(
            SessionEvent user, String text, EditHistory state, boolean mustClarify) {
        if (mustClarify) {
            clarify(user, text, state.source());
            return true;
        }
        return false;
    }

    private static boolean canFallbackToModel(
            boolean allowModelFallback,
            boolean history,
            boolean confirmed,
            @Nullable SessionEvent pending) {
        return allowModelFallback && !history && !confirmed && pending == null;
    }

    private record ApplyFlags(
            boolean history, boolean explicit, boolean undo, boolean allowModelFallback) {}

    private static boolean undo(String text) {
        return UNDO.matcher(text).matches()
                || UNDO_DATE.matcher(text).matches()
                || UNDO_GROUP.matcher(text).matches();
    }

    private static boolean blocked(
            EditHistory state, String text, boolean confirmed, boolean history, boolean explicit) {
        return state.pending() != null
                && !confirmed
                && !history
                && (explicit || QueryEdits.command(text) || EditLanguage.continuation(text));
    }

    private boolean apply(
            SessionEvent user,
            String text,
            Scope scope,
            AgentService.Ask how,
            SessionEvent previous,
            EditHistory state,
            ApplyFlags flags) {
        var body = JSON.valueToTree(previous.payload());
        var raw = JSON.valueToTree(EditHistory.effectiveQuery(previous));
        if (!raw.path("metrics").isArray()) {
            return false;
        }
        var base = queries.parser().parse(raw);
        if (UNDO_DATE.matcher(text).matches() && !lastDateOnly(state, base)
                || UNDO_GROUP.matcher(text).matches() && !lastGroupOnly(state, base)) {
            clarify(user, text, state.source());
            return true;
        }
        if (!accepts(text, body, base, flags.history(), flags.explicit())) {
            return false;
        }
        var model = semantics.current(scope);
        var lineage = JSON.treeToValue(body.path("result").path("lineage"), Lineage.class);
        var next = edited(base, lineage, scope, how.datasets(), model, flags.history(), text);
        if (next == null
                && flags.allowModelFallback()
                && !base.needsFullCalculation()
                && base.metrics().stream().noneMatch(m -> m.projection() != null)) {
            return false;
        }
        if (next == null
                || QueryRequirements.problem(text, next, model, queries.today()) != null
                || !sameDates(base, next, lineage, scope, model)
                || !flags.history()
                        && checks.verify(queries, text, model, scope, base, next) != null) {
            clarify(user, text, previous.seq());
            return true;
        }
        var parent = flags.undo() ? previous.payload().get("editedFrom") : state.source();
        if (EditHistory.current(events, user)) {
            respond(
                    user,
                    text,
                    scope,
                    model,
                    previous,
                    base,
                    next,
                    lineage,
                    parent instanceof Number n ? n.longValue() : 0);
        }
        return true;
    }

    private boolean lastGroupOnly(EditHistory state, SemanticQuery target) {
        var last = state.last();
        if (last == null) {
            return false;
        }
        var q = queries.parser().parse(JSON.valueToTree(EditHistory.effectiveQuery(last)));
        return !q.dimensions().equals(target.dimensions())
                && target.equals(
                        new SemanticQuery(
                                q.version(),
                                q.dataset(),
                                q.metrics(),
                                q.derived(),
                                target.dimensions(),
                                q.filters(),
                                q.having(),
                                q.time(),
                                q.orderBy(),
                                q.limit(),
                                q.options()));
    }

    private boolean lastDateOnly(EditHistory state, SemanticQuery target) {
        var last = state.last();
        var targetTime = target.time();
        if (last == null || targetTime == null) {
            return false;
        }
        var q = queries.parser().parse(JSON.valueToTree(EditHistory.effectiveQuery(last)));
        var t = q.time();
        if (t == null || java.util.Objects.equals(t.range(), targetTime.range())) {
            return false;
        }
        var restored =
                new io.staffos.query.protocol.TimeSpec(
                        t.field(),
                        t.grain(),
                        targetTime.range(),
                        t.compare(),
                        t.timezone(),
                        t.calendar(),
                        t.days());
        return target.equals(
                new SemanticQuery(
                        q.version(),
                        q.dataset(),
                        q.metrics(),
                        q.derived(),
                        q.dimensions(),
                        q.filters(),
                        q.having(),
                        restored,
                        q.orderBy(),
                        q.limit(),
                        q.options()));
    }

    private boolean requested(EditHistory state, String text, Scope scope) {
        return QueryEdits.explicit(text)
                || EditIntent.command(text)
                || state.last() != null
                        && EditIntent.namesMetric(text, semantics.current(scope), scope);
    }

    private void discard(SessionEvent user, EditHistory state, Scope scope, List<String> datasets) {
        if (!state.reusable(queries, scope, datasets)) {
            clarify(user, "", state.source());
            return;
        }
        String session = user.sessionId();
        events.append(session, EventType.INTENT, Map.of("intent", "CHAT"));
        events.append(
                session,
                EventType.DIALOGUE,
                Map.of("text", "已放弃未生效的修改。可以从上一次成功的查询继续。", "editCancelledFrom", state.source()));
        events.append(session, EventType.TURN_DONE, Map.of());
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
        boolean replaced =
                !base.metrics().equals(next.metrics())
                        && (EditLanguage.replaceable(base)
                                || RatioEdit.replaceableFormula(base)
                                || RatioEdit.simple(base) && RatioEdit.simple(next));
        return allowed(next, lineage, scope, datasets, model, replaced) ? next : null;
    }

    /** 能保留原帧时由已有解析器重绑环比、变化列、百分位及明细条件，不能直接复制上期列名。 */
    private static boolean frameEdit(
            tools.jackson.databind.JsonNode body, String input, SemanticQuery base) {
        if (!body.has("frame")
                || base.needsFullCalculation()
                || base.metrics().stream().anyMatch(m -> m.projection() != null)) {
            return false;
        }
        String text = input.replaceFirst("呢?[。？?]?$", "");
        if (text.matches("按[^，,。?？]{1,25}拆开")
                || text.matches("(?:只看|只保留|筛选)(?:前|后)[0-9.]+[%％]的?")) {
            return true;
        }
        if ((base.detailRows() || body.has("followUp"))
                && text.matches("(?:只看|只保留|筛选)[^，,。?？]+")
                && PresenceEdit.parse(text) == null
                && !EditIntent.unsupported(text)) {
            return true;
        }
        if (io.staffos.agent.nlq.EditPeriod.command(text)) {
            var time = base.time();
            return time == null || !time.compare().isEmpty() || base.detailRows();
        }
        return text.matches("换成(?!按|看)[^，,。?？]+")
                && !text.matches(LEXICON.expand(".*(?:{{previous.calculate}}).*"))
                && !body.has("editedFrom");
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
        if (!history && frameEdit(body, text, base)) {
            return false;
        }
        if (history || explicit) {
            return true;
        }
        if (body.has("frame")
                && text.matches(LEXICON.expand("^(?:只看|只保留|筛选)(?:{{previous.bound}}).+"))) {
            return false;
        }
        // 与回答保存帧时使用相同的判定，包括只有行级字段比较、没有投影或派生列的查询。
        var filters = base.filters();
        boolean full =
                base.needsFullCalculation()
                        || filters != null
                                && filters.leaves().stream().anyMatch(f -> "is_null".equals(f.op()))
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

    private void respond(
            SessionEvent user,
            String message,
            Scope scope,
            SemanticModel model,
            SessionEvent previous,
            SemanticQuery base,
            SemanticQuery next,
            Lineage lineage,
            long parent) {
        var session = user.sessionId();
        events.append(session, EventType.INTENT, Map.of("intent", "QUERY"));
        var hints = measureHints(next, base, model, previous);
        var answer = queries.answer(next, scope);
        var result = answer.result();
        if (!EditHistory.current(events, user)) {
            return;
        }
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
        var payload = answers.answered(message, parsed, answer, model, scope, null);
        payload.put("replyTo", user.seq());
        if (parent > 0) {
            payload.put("editedFrom", parent);
        }
        if (previous.seq() != parent) {
            payload.put("restoredFrom", previous.seq());
        }
        if (!parsed.frame().toQuery().equals(next)) {
            payload.remove("frame");
            payload.put("suggestions", List.of());
            payload.put("conditions", List.of());
            payload.put("standalone", message);
        }
        events.append(session, EventType.ANSWER, payload);
        events.append(session, EventType.TURN_DONE, Map.of());
    }

    private static List<String> measureHints(
            SemanticQuery next, SemanticQuery base, SemanticModel model, SessionEvent previous) {
        var hints = new ArrayList<String>();
        for (var m : next.metrics()) {
            if (m.projection() == null) {
                hints.add("指标：" + model.metric(m.metric()).orElseThrow().name());
            }
        }
        // 只有指标和公式都没变时，上一轮的计算说明才仍然适用。
        if (base.metrics().equals(next.metrics())
                && base.derived().equals(next.derived())
                && !changedPresence(base, next)) {
            for (var hint : JSON.valueToTree(previous.payload()).path("understood")) {
                var value = hint.asString("");
                if (value.startsWith("计算：") || value.startsWith("合计：")) {
                    hints.add(value);
                }
            }
        }
        if ((!base.metrics().equals(next.metrics()) || !base.derived().equals(next.derived()))
                && RatioEdit.simple(next)) {
            hints.add(RatioEdit.explain(next, model));
        }
        return hints;
    }

    private static boolean changedPresence(SemanticQuery before, SemanticQuery after) {
        var filters = before.filters();
        return filters != null
                && !java.util.Objects.equals(filters, after.filters())
                && filters.leaves().stream().anyMatch(f -> "is_null".equals(f.op()));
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
        if ("is_null".equals(node.op())) {
            return name + (Boolean.TRUE.equals(node.value()) ? "为空" : "非空（含零）");
        }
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
                        EditIntent.reason(text, source),
                        "options",
                        List.of(),
                        "editSource",
                        source));
        events.append(session, EventType.TURN_DONE, Map.of());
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
