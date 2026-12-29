package io.staffos.app.intelligence;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.Lineage;
import io.staffos.query.result.QueryQuality;
import io.staffos.query.result.QueryResult;
import io.staffos.query.time.ResolvedTime;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 核对会话的原始依据。查询和筛选只从本人仍可访问的原事件中还原。 */
@Service
public class AnswerEvidence {
    private final JdbcClient jdbc;
    private final QueryService queries;
    private final SemanticRepository semantics;
    private final JsonMapper json;

    public AnswerEvidence(
            JdbcClient jdbc, QueryService queries, SemanticRepository semantics, JsonMapper json) {
        this.jdbc = jdbc;
        this.queries = queries;
        this.semantics = semantics;
        this.json = json;
    }

    public record Basis(
            String id,
            String kind,
            @Nullable Instant executedAt,
            Instant servedAt,
            boolean cached,
            List<Lineage> traces,
            @Nullable SemanticQuery original,
            boolean truncated,
            @Nullable QueryQuality checked,
            @Nullable QueryQuality current,
            List<String> differences,
            boolean canRecheck,
            String limitation) {}

    public record Rechecked(Basis basis, QueryResult result) {}

    private record Source(
            String kind, @Nullable Instant executedAt, Instant servedAt, JsonNode payload) {}

    private record Fixed(SemanticQuery query, ResolvedTime dates) {}

    public SessionEvent visible(SessionEvent event, Scope scope) {
        var type = event.type();
        if (!List.of(EventType.ANSWER, EventType.REPORT, EventType.NODE_DONE, EventType.REVIEW)
                .contains(type)) {
            return event;
        }
        JsonNode payload = json.valueToTree(event.payload());
        if (safe(payload, scope)) {
            return event;
        }
        var data = Map.<String, Object>of("text", "权限或数据范围已变化，请重新提问。", "accessChanged", true);
        return new SessionEvent(
                event.sessionId(),
                event.seq(),
                EventType.ANSWER,
                data,
                event.at(),
                event.operationId());
    }

    /** 会话回放、报告下载及复核共用权限判断。 */
    public boolean safe(JsonNode payload, Scope scope) {
        try {
            if (payload.has("readAccess")
                    && !queries.accessFingerprint(scope)
                            .equals(payload.path("readAccess").asString(""))) {
                return false;
            }
            if (payload.has("accessVersion")
                    && !scope.permissionFingerprint()
                            .equals(payload.path("accessVersion").asString(""))) {
                return false;
            }
            for (var ref : payload.path("objectRefs")) {
                OntologyPaths.resolve(
                        semantics.current(scope),
                        scope,
                        json.treeToValue(ref, io.staffos.semantic.model.OntologyAsset.Ref.class),
                        List.of());
            }

            List<Lineage> evidence = traces(payload);
            if (payload.has("result") && payload.path("result").isObject() && evidence.isEmpty()) {
                return false;
            }
            if (payload.has("report") && !payload.has("accessVersion") && evidence.isEmpty()) {
                return false;
            }
            return evidence.stream().allMatch(l -> queries.mayReplay(l, scope));
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private List<Lineage> traces(JsonNode payload) {
        List<Lineage> list = new ArrayList<>();
        JsonNode answer = payload.path("result").path("lineage");
        if (answer.isObject()) {
            list.add(json.treeToValue(answer, Lineage.class));
        }
        if (payload.path("lineage").isObject()) {
            list.add(json.treeToValue(payload.path("lineage"), Lineage.class));
        }
        for (var step : payload.path("stepLineages")) {
            list.add(json.treeToValue(step.path("lineage"), Lineage.class));
        }
        return List.copyOf(list);
    }

    private Source source(Scope scope, String id) {
        Source source =
                jdbc.sql(
                                """
                                SELECT a.parent_kind,a.executed_at,a.served_at,e.payload
                                  FROM answer_evidence a JOIN chat_session s
                                    ON s.id=a.parent_id AND s.owner=a.owner AND s.tenant=a.tenant
                                  JOIN session_event e ON e.session_id=s.id AND e.seq=a.event_seq AND e.type=a.parent_kind
                                  WHERE a.tenant=? AND a.owner=? AND a.id=?
                                """)
                        .params(scope.tenant(), scope.userId(), id)
                        .query((rs, n) -> {
                            var executed = rs.getTimestamp("executed_at");
                            return new Source(
                                    rs.getString("parent_kind"),
                                    executed == null ? null : executed.toInstant(),
                                    rs.getTimestamp("served_at").toInstant(),
                                    json.readTree(rs.getString("payload")));
                        })
                        .optional()
                        .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "未找到可用的核对依据"));
        if (!safe(source.payload(), scope)) {
            throw new BiException(
                    ErrorCode.PERMISSION_DENIED,
                    "权限或数据范围已变化，暂不能核对原答案",
                    Map.of("reason", "ACCESS_CHANGED"));
        }
        return source;
    }

    /** 来源必须是当前用户本人的会话。不可见、已删除与不存在的来源使用同一个提示。 */
    SemanticQuery reusable(Scope scope, String session, long seq) {
        final var unavailable = new BiException(ErrorCode.NOT_FOUND, "没有可复用的回答，请重新提问。");
        String id =
                jdbc.sql(
                                "SELECT id FROM answer_evidence WHERE tenant=? AND owner=? AND"
                                        + " parent_id=? AND event_seq=? AND parent_kind=?")
                        .params(scope.tenant(), scope.userId(), session, seq, EventType.ANSWER)
                        .query(String.class)
                        .optional()
                        .orElseThrow(() -> unavailable);
        try {
            var payload = source(scope, id).payload();
            var original = traces(payload);
            if (original.size() != 1
                    || original.getFirst().unverified()
                    || payload.has("objectRefs")
                    || !payload.path("query").isObject()) {
                throw unavailable;
            }
            var query = queries.parser().parse(effective(payload));
            var compiled = queries.compile(query, scope);
            if (!compiled.calibers().equals(original.getFirst().calibers())
                    || !compiled.datasets().equals(original.getFirst().datasets())) {
                throw new BiException(ErrorCode.CONFLICT, "来源口径已更新，请重新提问。");
            }
            return query;
        } catch (BiException problem) {
            if (problem.code() == ErrorCode.CONFLICT) {
                throw problem;
            }
            throw unavailable;
        }
    }

    public Basis inspect(Scope scope, String id) {
        return basis(scope, id, source(scope, id), null);
    }

    private Basis basis(Scope scope, String id, Source source, @Nullable QueryResult rerun) {
        var body = source.payload();
        var old = body.path("result");
        var lineage = traces(body).stream().map(Lineage::withoutSqlParams).toList();
        var checked = old.isObject() ? old.path("quality") : body.path("quality");
        QueryQuality original =
                checked.isObject() ? json.treeToValue(checked, QueryQuality.class) : null;
        var differences = new ArrayList<String>();
        boolean truncated = old.path("truncated").asBoolean(false);
        if (truncated || (rerun != null && rerun.truncated())) {
            differences.add("INCOMPLETE");
        }
        var fixed = fixed(body, lineage);
        boolean allowed = false;
        QueryQuality current = null;
        String limitation = "原事件没有可完整还原的单条查询，仅提供历史依据。";
        if (body.path("query")
                .path("time")
                .path("range")
                .path("relative")
                .asString("")
                .equals("all_records")) {
            limitation = "全部记录按查询时的当前状态统计，无法还原当时状态。请重新提问查看最新状态。";
        }
        if (fixed != null) {
            try {
                var compiled = queries.compile(fixed.query(), scope);
                allowed = fixed.dates().equals(compiled.resolvedTime());
                limitation = allowed ? "按原日期和现有权限重算。数据版本标记不能还原历史数据快照。" : "对比期或日历已变化，无法完整还原原日期集合。";
                if (allowed) {
                    var trace = lineage.getFirst();
                    current =
                            rerun == null
                                    ? queries.qualityFor(fixed.query(), scope)
                                    : rerun.quality();
                    if (!compiled.calibers().equals(trace.calibers())) {
                        differences.add("CALIBER_CHANGED");
                    }
                    if (!Objects.equals(current, original)) {
                        differences.add("CHECK_CHANGED");
                    }
                    if (!queries.currentDataVersion(compiled.dataSource())
                            .equals(trace.dataAsOf())) {
                        differences.add("DATA_SIGNAL_CHANGED");
                    }
                    if (rerun != null
                            && !json.valueToTree(rerun.rows()).equals(old.path("rows"))
                            && !differences.contains("CALIBER_CHANGED")
                            && !differences.contains("DATA_SIGNAL_CHANGED")) {
                        differences.add("UNEXPLAINED");
                    }
                }
            } catch (BiException refused) {
                allowed = false;
                limitation = "当前口径或条件无法完整编译，请重新提问。";
            }
        }
        return new Basis(
                id,
                source.kind(),
                source.executedAt(),
                source.servedAt(),
                old.path("cached").asBoolean(false),
                lineage,
                fixed == null ? null : fixed.query(),
                truncated,
                original,
                current,
                List.copyOf(differences),
                allowed,
                limitation);
    }

    private static JsonNode effective(JsonNode body) {
        return body.hasNonNull("effectiveQuery") ? body.path("effectiveQuery") : body.path("query");
    }

    private @Nullable Fixed fixed(JsonNode body, List<Lineage> lineage) {
        if (lineage.size() != 1 || !body.path("query").isObject()) {
            return null;
        }
        ResolvedTime dates = lineage.getFirst().resolvedTime();
        if (dates == null || lineage.getFirst().unverified()) {
            return null;
        }
        try {
            var q = queries.parser().parse(effective(body));
            var t = q.time();
            var asked = t == null ? null : t.range();
            var range =
                    new TimeSpec.TimeRange(
                            null,
                            null,
                            dates.start(),
                            dates.end(),
                            asked == null ? null : asked.lastYear());
            var locked =
                    new TimeSpec(
                            t == null ? null : t.field(),
                            t == null ? null : t.grain(),
                            range,
                            t == null ? List.of() : t.compare(),
                            dates.timezone(),
                            dates.calendar(),
                            t == null ? null : t.days());
            return new Fixed(
                    new SemanticQuery(
                            q.version(),
                            q.dataset(),
                            q.metrics(),
                            q.derived(),
                            q.dimensions(),
                            q.filters(),
                            q.having(),
                            locked,
                            q.orderBy(),
                            q.limit(),
                            q.options()),
                    dates);
        } catch (RuntimeException missing) {
            return null;
        }
    }

    public Rechecked recheck(Scope scope, String id) {
        var saved = source(scope, id);
        var fixed = fixed(saved.payload(), traces(saved.payload()));
        if (fixed == null) {
            throw cannot();
        }
        var model = semantics.current(scope);
        if (!fixed.dates().equals(queries.compile(fixed.query(), model, scope).resolvedTime())) {
            throw cannot();
        }
        var result = queries.execute(fixed.query(), model, scope);
        if (!fixed.dates().equals(result.lineage().resolvedTime())
                || semantics.current(scope).version() != model.version()
                || !queries.mayReplay(result.lineage(), scope)) {
            throw cannot();
        }
        var basis = basis(scope, id, source(scope, id), result);
        if (!basis.canRecheck()) {
            throw cannot();
        }
        return new Rechecked(basis, result);
    }

    private static BiException cannot() {
        return new BiException(ErrorCode.CONFLICT, "原条件、日历或权限已变化，无法按原日期重算");
    }
}
