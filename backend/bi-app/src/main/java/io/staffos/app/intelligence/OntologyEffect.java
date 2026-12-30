package io.staffos.app.intelligence;

import io.staffos.agent.event.SessionEvent;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.semantic.model.OntologyAsset.Ref;
import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 只核对同一资产、同一场景、同一权限类别的样本。无样本不计算正确率。 */
@Component
public class OntologyEffect {
    public enum Mode {
        OFF,
        SHADOW,
        ACTIVE
    }

    public record OntologySetting(long revision, Mode mode) {}

    public record OntologyModeChange(long expectedRev, Mode mode) {}

    public record WindowStats(
            String period,
            String cohort,
            String mode,
            long tasks,
            long resolved,
            long clarified,
            long corrected,
            long reviewed,
            long wrong,
            long unresolved) {}

    public record Outcomes(
            LocalDate published, LocalDate through, List<WindowStats> windows, boolean complete) {}

    private final JdbcClient db;
    private final ZoneId zone;

    public OntologyEffect(JdbcClient db, ZoneId zone) {
        this.db = db;
        this.zone = zone;
    }

    public OntologySetting setting(Scope scope) {
        return db.sql(
                        "SELECT revision,mode FROM ontology_mode WHERE tenant=? ORDER BY revision"
                                + " DESC LIMIT 1")
                .param(scope.tenant())
                .query((r, n) -> new OntologySetting(r.getLong(1), Mode.valueOf(r.getString(2))))
                .optional()
                .orElse(new OntologySetting(0, Mode.SHADOW));
    }

    @Transactional
    public OntologySetting change(Scope scope, OntologyModeChange input) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅租户管理员可以切换解析模式");
        }
        if (input.mode() == null || input.expectedRev() != setting(scope).revision()) {
            throw OntologyPaths.changed();
        }
        try {
            db.sql(
                            "INSERT INTO ontology_mode(tenant,revision,mode,actor,changed_at)"
                                    + " VALUES(?,?,?,?,CURRENT_TIMESTAMP)")
                    .params(
                            scope.tenant(),
                            input.expectedRev() + 1,
                            input.mode().name(),
                            scope.userId())
                    .update();
        } catch (org.springframework.dao.DuplicateKeyException conflict) {
            throw OntologyPaths.changed();
        }
        return setting(scope);
    }

    /** 显式选择对象的查询与自动识别分开统计。含多个对象时每个对象记一次。 */
    public void record(
            Scope scope,
            SessionEvent event,
            List<Ref> refs,
            String mode,
            boolean resolved,
            boolean clarified) {
        record(scope, event, refs, mode, resolved, clarified, "DEFINITION");
    }

    void record(
            Scope scope,
            SessionEvent event,
            List<Ref> refs,
            String mode,
            boolean resolved,
            boolean clarified,
            String entry) {
        if (scope.hasRole("acceptance")) {
            return;
        }
        var cohort =
                Hashing.sha256(scope.roles().stream().sorted().toList() + "|" + scope.clearance())
                        .substring(0, 12);
        for (var ref : refs.stream().distinct().toList()) {
            try {
                db.sql(
                                """
                                INSERT INTO ontology_task(tenant,session_id,seq,asset_id,asset_rev,business_day,cohort,mode,resolved,clarified,entry_source)
                                VALUES(?,?,?,?,?,?,?,?,?,?,?)
                                """)
                        .params(
                                scope.tenant(),
                                event.sessionId(),
                                event.seq(),
                                ref.id(),
                                ref.revision(),
                                Date.valueOf(LocalDate.now(zone)),
                                cohort,
                                mode,
                                resolved,
                                clarified,
                                entry)
                        .update();
            } catch (org.springframework.dao.DataAccessException ignored) {
                // 统计失败不能阻止回答或影响会话事件顺序。
                return;
            }
        }
    }

    public record SampleReview(String session, long seq, boolean correct) {}

    public void review(Scope scope, SampleReview request) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅独立复核人可以登记结果");
        }
        var n =
                db.sql(
                                """
                                UPDATE ontology_task SET reviewed_by=?,verdict=? WHERE tenant=? AND session_id=? AND seq=?
                                AND mode='MANUAL' AND reviewed_by IS NULL AND EXISTS
                                (SELECT 1 FROM chat_session s WHERE s.id=? AND s.tenant=? AND s.owner<>?)
                                """)
                        .params(
                                scope.userId(),
                                request.correct() ? "CORRECT" : "WRONG",
                                scope.tenant(),
                                request.session(),
                                request.seq(),
                                request.session(),
                                scope.tenant(),
                                scope.userId())
                        .update();
        if (n == 0) {
            throw OntologyPaths.hidden();
        }
    }

    public Outcomes outcomes(Scope scope, String id) {
        OntologyCatalog.requireAccess(scope);
        var at =
                db.sql(
                                "SELECT published_at FROM ontology_release WHERE tenant=? AND id=?"
                                        + " AND state='PUBLISHED'")
                        .params(scope.tenant(), id)
                        .query((r, n) -> r.getTimestamp(1).toInstant().atZone(zone).toLocalDate())
                        .optional()
                        .orElseThrow(OntologyPaths::hidden);
        var today = LocalDate.now(zone);
        var result = new ArrayList<WindowStats>();
        for (boolean before : List.of(true, false)) {
            var from = before ? at.minusDays(14) : at.plusDays(1);
            var until = before ? at : at.plusDays(15);
            var rows =
                    db.sql(
                                    """
                                    SELECT cohort, mode, COUNT(*) AS total,
                                        SUM(CASE WHEN resolved THEN 1 ELSE 0 END) AS solved,
                                        SUM(CASE WHEN clarified THEN 1 ELSE 0 END) AS asks,
                                        SUM(CASE WHEN rating='down' THEN 1 ELSE 0 END) AS corrected,
                                        COUNT(verdict) AS audited,SUM(CASE WHEN verdict='WRONG' THEN 1 ELSE 0 END) AS wrong_count
                                    FROM (SELECT DISTINCT t.session_id,t.seq,t.cohort,t.mode,t.resolved,t.clarified,t.verdict,f.rating
                                        FROM ontology_task t JOIN ontology_release_asset a ON a.tenant=t.tenant AND a.id=t.asset_id
                                        LEFT JOIN answer_feedback f ON f.tenant=t.tenant AND f.session_id=t.session_id AND f.seq=t.seq
                                        WHERE t.tenant=? AND a.bundle_id=? AND t.business_day>=? AND t.business_day<? AND t.business_day<?
                                          AND ((?=TRUE AND t.asset_rev=a.previous_rev) OR (?=FALSE AND t.asset_rev=a.rev))) tasks
                                    GROUP BY cohort,mode ORDER BY cohort,mode
                                    """)
                            .params(
                                    scope.tenant(),
                                    id,
                                    Date.valueOf(from),
                                    Date.valueOf(until),
                                    Date.valueOf(today),
                                    before,
                                    before)
                            .query((rs, n) ->
                                    new WindowStats(
                                            before ? "BEFORE" : "AFTER",
                                            rs.getString("cohort"),
                                            rs.getString("mode"),
                                            rs.getLong("total"),
                                            rs.getLong("solved"),
                                            rs.getLong("asks"),
                                            rs.getLong("corrected"),
                                            rs.getLong("audited"),
                                            rs.getLong("wrong_count"),
                                            rs.getLong("total") - rs.getLong("audited")))
                            .list();
            result.addAll(rows.stream().filter(row -> row.tasks() >= 5).toList());
        }
        return new Outcomes(
                at, today.minusDays(1), List.copyOf(result), !today.isBefore(at.plusDays(15)));
    }
}
