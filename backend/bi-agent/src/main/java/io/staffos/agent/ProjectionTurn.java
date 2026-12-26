package io.staffos.agent;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.Lineage;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/** 临时口径不可用基础指标帧追问。只在完整保留原查询时允许替换一个时间或分组。 */
record ProjectionTurn(
        SessionEventStore events,
        QueryService queries,
        SemanticRepository semantics,
        Answers answers) {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern GROUP =
            Pattern.compile("^(?:改为|改成|再)?按([^，,。？?]{1,25}?)(?:分组|拆分|看|统计)?(?:呢)?[？?]?$");
    private static final Pattern PERIOD =
            Pattern.compile("^(?:改为|改成|换成|那)?(今天|昨天|本周|上周|本月|上月|上个月)(?:呢)?[？?]?$");
    private static final Map<String, String> RANGES =
            Map.of(
                    "今天",
                    "today",
                    "昨天",
                    "yesterday",
                    "本周",
                    "this_week",
                    "上周",
                    "last_week",
                    "本月",
                    "this_month",
                    "上月",
                    "last_month",
                    "上个月",
                    "last_month");

    boolean handle(SessionEvent user, String message, Scope scope, AgentService.Ask how) {
        if (how.fresh() || how.choice() != null) {
            return false;
        }
        String text = message.strip();
        var group = GROUP.matcher(text);
        var period = PERIOD.matcher(text);
        if (!period.matches() && !group.matches()) {
            return false;
        }
        var previous = prior(user);
        if (previous == null) {
            return false;
        }
        var body = JSON.valueToTree(previous.payload());
        if (!body.path("query").path("metrics").isArray()) {
            return false;
        }
        boolean projected = false;
        for (var m : body.path("query").path("metrics")) {
            if (m.hasNonNull("projection")) {
                projected = true;
            }
        }
        if (!projected) {
            return false;
        }
        var model = semantics.current(scope);
        var lineage = JSON.treeToValue(body.path("result").path("lineage"), Lineage.class);
        var base = queries.parser().parse(body.path("query"));
        String dimension = group.matches() ? group.group(1) : null;
        String time = period.matches() ? period.group(1) : null;
        var next = replace(base, model, scope, dimension, time);
        var session = user.sessionId();
        events.append(session, EventType.INTENT, Map.of("intent", "QUERY"));
        if (next == null
                || lineage == null
                || !allowed(next, lineage, scope, how.datasets(), model)) {
            events.append(
                    session,
                    EventType.CLARIFICATION,
                    Map.of(
                            "kind",
                            "replace",
                            "text",
                            text,
                            "question",
                            "无法完整沿用原有口径，请重新说明指标、条件和日期。",
                            "options",
                            List.of()));
        } else {
            List<String> hints = new ArrayList<>();
            for (var hint : body.path("understood")) {
                String value = hint.asString("");
                if (!value.startsWith(time != null ? "时间：" : "分组：")) {
                    hints.add(value);
                }
            }
            hints.add(time != null ? "时间：" + time : "分组：" + dimension);
            var result = queries.execute(next, scope);
            var parsed =
                    new ParseOutcome.Understood(next, QuestionFrame.fromQuery(next, hints), "rule");
            events.append(
                    session,
                    EventType.ANSWER,
                    answers.answered(message, parsed, result, model, scope, null));
        }
        events.append(session, EventType.TURN_DONE, Map.of());
        return true;
    }

    private @Nullable SessionEvent prior(SessionEvent user) {
        for (var event : events.after(user.sessionId(), 0).reversed()) {
            if (event.seq() >= user.seq()) {
                continue;
            }
            if (event.type().equals(EventType.ANSWER)) {
                return event;
            }
            if (event.type().equals(EventType.USER_MESSAGE)) {
                break;
            }
        }
        return null;
    }

    private boolean allowed(
            SemanticQuery query,
            Lineage lineage,
            Scope scope,
            List<String> datasets,
            SemanticModel model) {
        if (lineage.unverified()
                || lineage.modelVersion() != model.version()
                || !queries.mayReplay(lineage, scope)
                || !datasets.isEmpty() && !datasets.containsAll(lineage.datasets())) {
            return false;
        }
        try {
            var next = queries.compile(query, model, scope);
            return lineage.calibers().equals(next.calibers())
                    && lineage.datasets().equals(next.datasets());
        } catch (BiException e) {
            return false;
        }
    }

    static @Nullable SemanticQuery replace(
            SemanticQuery q,
            SemanticModel model,
            Scope scope,
            @Nullable String name,
            @Nullable String period) {
        var time = q.time();
        if (time == null
                || time.allRecords()
                || time.days() != null
                || time.grain() != null
                || !time.compare().isEmpty()
                || q.detailRows()
                || q.having() != null
                || q.dimensions().size() > 1
                || q.metrics().stream().noneMatch(m -> m.projection() != null)) {
            return null;
        }
        var dimensions = q.dimensions();
        if (period != null) {
            if (!RANGES.containsKey(period) || name != null) {
                return null;
            }
            time =
                    new TimeSpec(
                            time.field(),
                            null,
                            TimeSpec.TimeRange.relative(RANGES.get(period), null),
                            List.of(),
                            time.timezone(),
                            time.calendar());
        } else {
            if (name == null || q.limit() != null || q.dataset() == null) {
                return null;
            }
            var ds = model.dataset(q.dataset()).orElse(null);
            if (ds == null) {
                return null;
            }
            var options =
                    model.dimensions().stream()
                            .filter(d -> d.name().equals(name) || d.synonyms().contains(name))
                            .filter(d ->
                                    SemanticSearch.visible(model, d.domain(), scope)
                                            && ds.fieldForDimension(d.key()).isPresent())
                            .toList();
            if (options.size() != 1) {
                return null;
            }
            dimensions = List.of(DimensionRef.of(options.getFirst().key()));
        }
        return new SemanticQuery(
                q.version(),
                q.dataset(),
                q.metrics(),
                q.derived(),
                dimensions,
                q.filters(),
                q.having(),
                time,
                q.orderBy(),
                q.limit(),
                q.options());
    }
}
