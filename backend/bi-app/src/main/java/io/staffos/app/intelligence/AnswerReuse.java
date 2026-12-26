package io.staffos.app.intelligence;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.dashboard.DashboardCodec;
import io.staffos.dashboard.DashboardRules;
import io.staffos.dashboard.DashboardService;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.monitor.MonitorCodec;
import io.staffos.monitor.MonitorService;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 本人回答的短期复用凭证。写入目标资产前重新验证来源、候选、版本与访问范围。 */
@Service
public class AnswerReuse {
    public record ReuseSource(String type, String sessionId, long seq) {}

    public record ReuseRequest(ReuseSource source, String action, JsonNode candidate) {}

    public record ReuseDecision(
            String decision,
            List<String> reasons,
            List<String> allowedEdits,
            long sourceRev,
            @Nullable Instant expiresAt,
            @Nullable String previewId) {}

    private record Ticket(
            String session,
            long seq,
            String candidate,
            String binding,
            Instant expires,
            @Nullable String saved,
            @Nullable String name) {}

    private final AnswerEvidence evidence;
    private final MonitorService monitors;
    private final DashboardService dashboards;
    private final QueryService queries;
    private final MonitorCodec alerts;
    private final DashboardCodec widgets;
    private final JsonMapper json;
    private final JdbcClient db;

    public AnswerReuse(
            AnswerEvidence evidence,
            MonitorService monitors,
            DashboardService dashboards,
            QueryService queries,
            MonitorCodec alerts,
            DashboardCodec widgets,
            JsonMapper json,
            JdbcClient db) {
        this.evidence = evidence;
        this.monitors = monitors;
        this.dashboards = dashboards;
        this.queries = queries;
        this.alerts = alerts;
        this.widgets = widgets;
        this.json = json;
        this.db = db;
    }

    public ReuseDecision preview(Scope scope, ReuseRequest request) {
        var source = request.source();
        var body = request.candidate();
        if (source == null
                || !"ANSWER".equals(source.type())
                || source.sessionId() == null
                || source.seq() < 1
                || body == null
                || !body.isObject()) {
            throw invalid();
        }
        var q = evidence.reusable(scope, source.sessionId(), source.seq());
        if ("CREATE_ALERT".equals(request.action())) {
            if (!MonitorService.canCreate(scope)) {
                throw hidden();
            }
            var lost = AlertReuse.unsupported(q);
            if (!lost.isEmpty()) {
                return refused(source, lost);
            }
            if (!(alerts.spec(body) instanceof AlertSpec alert)) {
                throw invalid();
            }
            var differences = AlertReuse.differences(q, alert);
            if (!differences.isEmpty()) {
                return refused(source, differences);
            }
            monitors.previewAlert(scope, alert);
            return issue(scope, source, q, alertDigest(alert));
        }
        if ("ADD_WIDGET".equals(request.action())) {
            if (!DashboardService.canCreate(scope)) {
                throw hidden();
            }
            var widget = widgets.widget(body);
            DashboardRules.validateWidget(widget);
            if (!q.equals(widget.query())
                    || !widget.calculations().isEmpty()
                    || widget.pivot() != null
                    || widget.followTime() && !DashboardRules.canFollowTime(q)) {
                return new ReuseDecision(
                        "BLOCKED", List.of("QUERY_CHANGED"), List.of(), source.seq(), null, null);
            }
            return issue(scope, source, q, widgetDigest(widget));
        }
        throw invalid();
    }

    private static ReuseDecision refused(ReuseSource source, List<String> reasons) {
        return new ReuseDecision("NEW_ONLY", reasons, List.of(), source.seq(), null, null);
    }

    private ReuseDecision issue(
            Scope scope, ReuseSource source, SemanticQuery query, String candidate) {
        Instant now = Instant.now();
        String id = Ids.newId("reuse");
        Instant expires = now.plus(Duration.ofMinutes(5));
        db.sql("DELETE FROM answer_reuse WHERE expires_at <= ?")
                .param(Timestamp.from(now))
                .update();
        db.sql(
                        """
                        INSERT INTO answer_reuse(tenant,owner,id,session_id,event_seq,candidate_digest,binding_digest,expires_at)
                        VALUES(?,?,?,?,?,?,?,?)
                        """)
                .params(
                        scope.tenant(),
                        scope.userId(),
                        id,
                        source.sessionId(),
                        source.seq(),
                        candidate,
                        binding(scope, query),
                        Timestamp.from(expires))
                .update();
        return new ReuseDecision("EXACT", List.of(), List.of(), source.seq(), expires, id);
    }

    private String alertDigest(AlertSpec alert) {
        return Hashing.sha256("CREATE_ALERT:" + alerts.write(alert));
    }

    private String widgetDigest(Widget widget) {
        return Hashing.sha256("ADD_WIDGET:" + json.writeValueAsString(widget));
    }

    private String binding(Scope scope, SemanticQuery query) {
        var c = queries.compile(query, scope);
        return Hashing.sha256(
                c.aclFingerprint()
                        + "|"
                        + scope.permissionFingerprint()
                        + "|"
                        + c.modelVersion()
                        + "|"
                        + c.fingerprint());
    }

    private Ticket verify(Scope scope, String id, String candidate) {
        var ticket =
                db.sql(
                                """
                                SELECT session_id,event_seq,candidate_digest,binding_digest,expires_at,saved_id,name_digest
                                FROM answer_reuse WHERE tenant=? AND owner=? AND id=? FOR UPDATE
                                """)
                        .params(scope.tenant(), scope.userId(), id)
                        .query((rs, i) ->
                                new Ticket(
                                        rs.getString(1),
                                        rs.getLong(2),
                                        rs.getString(3),
                                        rs.getString(4),
                                        rs.getTimestamp(5).toInstant(),
                                        rs.getString(6),
                                        rs.getString(7)))
                        .optional()
                        .orElseThrow(AnswerReuse::hidden);
        if (!ticket.expires().isAfter(Instant.now()) || !candidate.equals(ticket.candidate())) {
            throw changed();
        }
        var query = evidence.reusable(scope, ticket.session(), ticket.seq());
        if (!ticket.binding().equals(binding(scope, query))) {
            throw changed();
        }
        return ticket;
    }

    @Transactional
    public MonitorService.ItemView createAlert(
            Scope scope, String id, String name, AlertSpec alert) {
        var ticket = verify(scope, id, alertDigest(alert));
        monitors.previewAlert(scope, alert);
        String digest = Hashing.sha256(name);
        String saved = ticket.saved();
        if (saved != null) {
            if (!digest.equals(ticket.name())) {
                throw changed();
            }
            return monitors.get(scope, saved);
        }
        var created = monitors.create(scope, name, alert);
        remember(scope, id, created.item().id(), digest);
        return created;
    }

    @Transactional
    public void addWidget(Scope scope, String id, String dashboard, Widget widget) {
        var ticket = verify(scope, id, widgetDigest(widget));
        if (ticket.saved() != null) {
            if (!dashboard.equals(ticket.saved())) {
                throw changed();
            }
            return;
        }
        dashboards.addWidget(scope, dashboard, widget);
        remember(scope, id, dashboard, Hashing.sha256(dashboard));
    }

    @Transactional
    public void verifyTrial(Scope scope, String id, AlertSpec alert) {
        var t = verify(scope, id, alertDigest(alert));
        if (t.saved() != null) {
            throw changed();
        }
    }

    private void remember(Scope scope, String id, String asset, String digest) {
        int n =
                db.sql(
                                "UPDATE answer_reuse SET saved_id=?,name_digest=? WHERE tenant=?"
                                        + " AND owner=? AND id=? AND saved_id IS NULL")
                        .params(asset, digest, scope.tenant(), scope.userId(), id)
                        .update();
        if (n != 1) {
            throw changed();
        }
    }

    private static BiException invalid() {
        return new BiException(ErrorCode.INVALID_REQUEST, "请提供完整的回答来源、动作和候选配置。");
    }

    private static BiException hidden() {
        return new BiException(ErrorCode.NOT_FOUND, "没有可复用的回答，请重新提问。");
    }

    private static BiException changed() {
        return new BiException(ErrorCode.CONFLICT, "预检已失效或条件已改变，请重新核对。");
    }
}
