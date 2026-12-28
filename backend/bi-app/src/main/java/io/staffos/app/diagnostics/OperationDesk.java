package io.staffos.app.diagnostics;

import io.staffos.app.diagnostics.OperationAnalytics.Filter;
import io.staffos.app.diagnostics.OperationAnalytics.OperationAction;
import io.staffos.app.diagnostics.OperationAnalytics.OperationOverview;
import io.staffos.app.diagnostics.OperationAnalytics.Sample;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 仅租户管理员可按接收时间查聚合。查询不提取会话正文、反馈说明或资产名。 */
@Service
public class OperationDesk {
    private static final int LIMIT = 25000;
    private static final int RECOVERY_LIMIT = 1001;
    private final JdbcClient db;
    private final JsonMapper json;
    private final Diagnostics diagnostics;

    public OperationDesk(JdbcClient db, JsonMapper json, Diagnostics diagnostics) {
        this.db = db;
        this.json = json;
        this.diagnostics = diagnostics;
    }

    private static void admin(Scope scope) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅管理员可查看运行总览");
        }
    }

    private static final String SELECT =
            """
            SELECT d.id, COALESCE(e.operation_terminal,d.summary) AS snapshot, e.delivery_level, e.delivery_mode, e.render_ms,
               EXISTS (SELECT 1 FROM answer_feedback f JOIN session_event a ON a.session_id=f.session_id AND a.seq=f.seq
                   WHERE f.tenant=d.tenant AND f.owner=d.owner AND f.session_id=d.session_id
                   AND a.operation_id=d.id AND f.rating='down') AS negative,
               r.revision AS r_rev,r.decision AS r_result,r.basis AS r_basis,r.actor AS r_actor,r.recorded_at AS r_at,
               h.revision AS h_rev,h.decision AS h_result,h.basis AS h_basis,h.actor AS h_actor,h.recorded_at AS h_at
            FROM operation_diagnostic d
            LEFT JOIN session_event e ON e.session_id=d.session_id AND e.operation_id=d.id AND e.type='turn_done'
               AND e.operation_terminal IS NOT NULL AND e.seq=(SELECT MIN(t.seq) FROM session_event t
                   WHERE t.session_id=d.session_id AND t.operation_id=d.id AND t.type='turn_done' AND t.operation_terminal IS NOT NULL)
            LEFT JOIN operation_followup r ON r.tenant=d.tenant AND r.operation_id=d.id AND r.lane='REVIEW'
               AND r.revision=(SELECT MAX(f.revision) FROM operation_followup f WHERE f.tenant=d.tenant AND f.operation_id=d.id AND f.lane='REVIEW')
            LEFT JOIN operation_followup h ON h.tenant=d.tenant AND h.operation_id=d.id AND h.lane='HANDLE'
               AND h.revision=(SELECT MAX(f.revision) FROM operation_followup f WHERE f.tenant=d.tenant AND f.operation_id=d.id AND f.lane='HANDLE')
            WHERE d.tenant=? AND d.started_at>=?
            """;

    private static OperationAction action(ResultSet r, String key, Scope scope)
            throws SQLException {
        long rev = r.getLong(key + "_rev");
        return rev == 0
                ? OperationAction.NONE
                : new OperationAction(
                        rev,
                        r.getString(key + "_result"),
                        r.getString(key + "_basis"),
                        scope.userId().equals(r.getString(key + "_actor")),
                        r.getTimestamp(key + "_at").toInstant());
    }

    private Sample parse(ResultSet r, Scope scope, Instant now, boolean persisted)
            throws SQLException {
        var s = json.readValue(r.getString("snapshot"), Operation.Snapshot.class);
        if (!s.operationId().equals(r.getString("id"))) {
            throw new IllegalArgumentException("编号不匹配");
        }
        int level = r.getInt("delivery_level");
        boolean saved = !r.wasNull();
        return new Sample(
                s,
                level,
                r.getObject("render_ms", Long.class),
                "recovery".equals(r.getString("delivery_mode")),
                persisted && r.getBoolean("negative"),
                persisted,
                saved,
                persisted ? action(r, "r", scope) : OperationAction.NONE,
                persisted ? action(r, "h", scope) : OperationAction.NONE,
                now);
    }

    private record Batch(List<Sample> rows, int invalid) {}

    private Batch load(
            JdbcClient.StatementSpec query, Scope scope, Instant now, boolean persisted) {
        return query.query(rs -> {
            List<Sample> rows = new ArrayList<>();
            int invalid = 0;
            while (rs.next()) {
                try {
                    var sample = parse(rs, scope, now, persisted);
                    if (sample.s().startedAt().isBefore(now)) {
                        rows.add(sample);
                    }
                } catch (RuntimeException badRecord) {
                    // 单条损坏的诊断不可掩盖其余操作，也不能当作成功。
                    invalid++;
                }
            }
            return new Batch(rows, invalid);
        });
    }

    @Transactional(
            readOnly = true,
            isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public OperationOverview overview(Scope scope, int hours, Filter filter, int page) {
        admin(scope);
        if (!List.of(24, 72, 168).contains(hours) || page < 0 || page > LIMIT / 12) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择最近 24 小时、3 天或 7 天和有效页码");
        }
        Instant cutoff = diagnostics.cutoff().toInstant();
        Instant now = Instant.now();
        Instant previous = now.minus(Duration.ofHours(2L * hours));
        Instant start = previous.isBefore(cutoff) ? cutoff : previous;
        var window = loadWindow(scope, start, now);
        return OperationAnalytics.overview(
                window.rows, now, hours, cutoff, window.limited, window.invalid, filter, page);
    }

    @Transactional(
            readOnly = true,
            isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public ReleaseComparison.ReleaseReport releases(Scope scope, int hours) {
        admin(scope);
        if (!List.of(24, 72, 168).contains(hours)) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择最近 24、72 或 168 小时");
        }
        Instant cutoff = diagnostics.cutoff().toInstant();
        Instant until = Instant.now();
        Instant from = until.minus(Duration.ofHours(hours));
        boolean shortened = cutoff.isAfter(from);
        Instant start = shortened ? cutoff : from;
        var window = loadWindow(scope, start, until);
        return ReleaseComparison.compare(
                diagnostics.release(),
                window.rows,
                start,
                until,
                shortened || window.limited,
                window.invalid);
    }

    private record Window(List<Sample> rows, boolean limited, int invalid) {}

    private Window loadWindow(Scope scope, Instant start, Instant now) {
        Batch primary =
                load(
                        db.sql(
                                        SELECT
                                                + " AND d.started_at<? ORDER BY d.started_at"
                                                + " DESC,d.id LIMIT ?")
                                .params(
                                        scope.tenant(),
                                        Timestamp.from(start),
                                        Timestamp.from(now),
                                        LIMIT + 1),
                        scope,
                        now,
                        true);
        // 回补缺少中间投影的已提交终态。只查本租户的事件锚点，不重发任务。
        Batch recovered =
                load(
                        db.sql(
                                        """
                                        SELECT e.operation_id AS id,e.operation_terminal AS snapshot,e.delivery_level,e.delivery_mode,e.render_ms
                                        FROM session_event e JOIN chat_session c ON c.id=e.session_id
                                        WHERE c.tenant=? AND e.type='turn_done' AND e.operation_terminal IS NOT NULL AND e.diagnosed_at>=?
                                          AND NOT EXISTS (SELECT 1 FROM operation_diagnostic d WHERE d.tenant=c.tenant AND d.id=e.operation_id)
                                        ORDER BY e.diagnosed_at DESC LIMIT ?
                                        """)
                                .params(scope.tenant(), Timestamp.from(start), RECOVERY_LIMIT),
                        scope,
                        now,
                        false);
        var rows = new java.util.LinkedHashMap<String, Sample>();
        primary.rows.forEach(x -> rows.put(x.s().operationId(), x));
        recovered.rows.stream()
                .filter(x -> !x.s().startedAt().isBefore(start))
                .forEach(x -> rows.putIfAbsent(x.s().operationId(), x));
        var ordered =
                rows.values().stream()
                        .sorted(
                                java.util.Comparator.comparing((Sample x) -> x.s().startedAt())
                                        .reversed()
                                        .thenComparing(x -> x.s().operationId()))
                        .limit(LIMIT)
                        .toList();
        return new Window(
                ordered,
                rows.size() > LIMIT
                        || primary.rows.size() + primary.invalid > LIMIT
                        || recovered.rows.size() + recovered.invalid >= RECOVERY_LIMIT,
                primary.invalid + recovered.invalid);
    }

    public enum OperationDecision {
        CORRECT,
        WRONG,
        INSUFFICIENT,
        CLAIM,
        CLOSED,
        REOPEN
    }

    public enum OperationBasis {
        OWNER_CHECK,
        CONTROL_REPORT,
        NO_EVIDENCE,
        INVESTIGATING,
        VERIFIED_RECOVERY,
        RECHECK
    }

    public record OperationFollowup(
            long revision, OperationDecision decision, OperationBasis basis) {}

    /** 仅登记人工核对结论。差评、复核状态和管理员处置互相独立，不写准入或学习信号。 */
    @Transactional
    public void record(Scope scope, UUID id, OperationFollowup draft) {
        admin(scope);
        if (draft == null
                || draft.decision() == null
                || draft.basis() == null
                || draft.revision() < 0) {
            throw invalid();
        }
        Instant now = Instant.now();
        var sample =
                db.sql(SELECT + " AND d.id=?")
                        .params(scope.tenant(), diagnostics.cutoff(), id.toString())
                        .query((rs, i) -> parse(rs, scope, now, true))
                        .optional()
                        .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "未找到可处理的诊断记录"));
        boolean review =
                switch (draft.decision()) {
                    case CORRECT, WRONG, INSUFFICIENT -> true;
                    default -> false;
                };
        var current = review ? sample.review() : sample.handling();
        if (current.revision() != draft.revision()) {
            throw conflict();
        }
        if (!allowed(sample, draft, current)) {
            throw invalid();
        }
        try {
            db.sql(
                            """
                            INSERT INTO operation_followup(tenant,operation_id,lane,revision,decision,basis,actor,recorded_at)
                            VALUES(?,?,?,?,?,?,?,?)
                            """)
                    .params(
                            scope.tenant(),
                            id.toString(),
                            review ? "REVIEW" : "HANDLE",
                            draft.revision() + 1,
                            draft.decision().name(),
                            draft.basis().name(),
                            scope.userId(),
                            Timestamp.from(now))
                    .update();
        } catch (DuplicateKeyException ex) {
            throw conflict();
        }
    }

    private static boolean allowed(
            Sample sample, OperationFollowup draft, OperationAction current) {
        var basis = draft.basis();
        return switch (draft.decision()) {
            case CORRECT, WRONG ->
                    sample.eligible()
                            && (basis == OperationBasis.OWNER_CHECK
                                    || basis == OperationBasis.CONTROL_REPORT);
            case INSUFFICIENT -> sample.eligible() && basis == OperationBasis.NO_EVIDENCE;
            case CLAIM ->
                    sample.affected()
                            && current.revision() == 0
                            && basis == OperationBasis.INVESTIGATING;
            case CLOSED ->
                    current.mine()
                            && ("CLAIM".equals(current.decision())
                                    || "REOPEN".equals(current.decision()))
                            && basis == OperationBasis.VERIFIED_RECOVERY;
            case REOPEN -> "CLOSED".equals(current.decision()) && basis == OperationBasis.RECHECK;
        };
    }

    private static BiException invalid() {
        return new BiException(ErrorCode.INVALID_REQUEST, "请检查操作状态、处理人和核对依据");
    }

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "处理记录已更新，请刷新后重试");
    }
}
