package io.staffos.app.intelligence;

import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.Turn;
import io.staffos.app.config.HintSettings;
import io.staffos.app.config.HintSettings.Mode;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 模式控制与词义发布分别版本化，任何实例在下一次问数时读取同一份租户设置。 */
@Service
public class HintRuntime {
    private final JdbcClient db;
    private final Clock clock;
    private final HintSettings settings;
    private final JsonMapper json;

    public HintRuntime(JdbcClient db, Clock clock, HintSettings settings, JsonMapper json) {
        this.db = db;
        this.clock = clock;
        this.settings = settings;
        this.json = json;
    }

    public record Setting(
            long revision,
            Mode mode,
            @Nullable Mode previous,
            @Nullable String actor,
            @Nullable Instant changedAt) {}

    public record Counts(
            Mode mode,
            long checks,
            long hits,
            long composed,
            long changed,
            long adopted,
            long rated,
            long disputed) {}

    public record Change(Long revision, Mode mode) {}

    Setting current(String tenant) {
        return db.sql(
                        """
                        SELECT revision, mode, previous_mode, actor, changed_at FROM hint_mode_change
                        WHERE tenant=? ORDER BY revision DESC LIMIT 1
                        """)
                .param(tenant)
                .query((rs, n) ->
                        new Setting(
                                rs.getLong(1),
                                Mode.valueOf(rs.getString(2)),
                                Mode.valueOf(rs.getString(3)),
                                rs.getString(4),
                                rs.getTimestamp(5).toInstant()))
                .optional()
                .orElseGet(() -> new Setting(0, settings.mode(), null, null, null));
    }

    public Setting update(Scope scope, Change change) {
        var revision = change.revision();
        if (change.mode() == null || revision == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择模式并提供当前版本");
        }
        return append(scope, revision, change.mode());
    }

    public Setting rollback(Scope scope, long revision) {
        return append(scope, revision, null);
    }

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "召回模式已变化，请刷新后重试");
    }

    private Setting append(Scope scope, long revision, @Nullable Mode requested) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅租户管理员可切换召回模式");
        }
        Setting latest = current(scope.tenant());
        if (revision != latest.revision()) {
            throw conflict();
        }
        Mode next = requested == null ? latest.previous() : requested;
        if (next == null || next == latest.mode()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "没有可应用的模式变更");
        }
        Instant now = clock.instant();
        try {
            db.sql(
                            """
                            INSERT INTO hint_mode_change(tenant,revision,previous_mode,mode,actor,changed_at)
                            VALUES(?,?,?,?,?,?)
                            """)
                    .params(
                            scope.tenant(),
                            revision + 1,
                            latest.mode().name(),
                            next.name(),
                            scope.userId(),
                            Timestamp.from(now))
                    .update();
        } catch (DuplicateKeyException ex) {
            throw conflict();
        }
        return new Setting(revision + 1, next, latest.mode(), scope.userId(), now);
    }

    public void observe(SessionEvent event, ParseOutcome.Recall recall) {
        db.sql(
                        """
                        INSERT INTO hint_decision(tenant,session_id,seq,mode,decision,changed,happened_at)
                        SELECT tenant,id,?,?,?,?,? FROM chat_session WHERE id=?
                        """)
                .params(
                        event.seq(),
                        recall.mode(),
                        recall.status().name(),
                        recall.changed(),
                        Timestamp.from(event.at()),
                        event.sessionId())
                .update();
    }

    /** 只关联同会话紧接着的真实选项与成功回答，重复点选、无关追问和影子试算均不计。 */
    public void selected(SessionEvent user, SessionEvent answer, Turn.Choice choice) {
        if (!user.sessionId().equals(answer.sessionId()) || !"replace".equals(choice.kind())) {
            return;
        }
        record Prior(long seq, String payload) {}
        var prior =
                db.sql(
                                """
                                SELECT d.seq,e.payload FROM hint_decision d
                                JOIN session_event e ON e.session_id=d.session_id AND e.seq=d.seq
                                WHERE d.session_id=? AND d.mode='ACTIVE' AND d.answer_seq IS NULL
                                AND d.decision IN ('AMBIGUOUS','COMPOSED','VECTOR') AND d.seq<?
                                AND NOT EXISTS (SELECT 1 FROM session_event m WHERE m.session_id=d.session_id
                                    AND m.type='user_message' AND m.seq>d.seq AND m.seq<?)
                                ORDER BY d.seq DESC LIMIT 1
                                """)
                        .params(user.sessionId(), user.seq(), user.seq())
                        .query((rs, n) -> new Prior(rs.getLong(1), rs.getString(2)))
                        .optional();
        if (prior.isEmpty()) {
            return;
        }
        var payload = json.readTree(prior.get().payload());
        if (!payload.path("original").asString("").equals(user.payload().get("text"))
                || !payload.path("text").asString("").equals(choice.text())) {
            return;
        }
        for (var option : payload.path("options")) {
            if (option.path("label").asString("").equals(choice.label())
                    && option.path("value").asString("").equals(choice.value())) {
                db.sql(
                                "UPDATE hint_decision SET answer_seq=? WHERE session_id=? AND seq=?"
                                        + " AND answer_seq IS NULL")
                        .params(answer.seq(), user.sessionId(), prior.get().seq())
                        .update();
                return;
            }
        }
    }

    List<Counts> counts(String tenant) {
        return db.sql(
                        """
                        SELECT d.mode, COUNT(*),
                          SUM(CASE WHEN d.decision IN ('AMBIGUOUS','COMPOSED','VECTOR') THEN 1 ELSE 0 END),
                          SUM(CASE WHEN d.decision='COMPOSED' THEN 1 ELSE 0 END),
                          SUM(CASE WHEN d.changed THEN 1 ELSE 0 END),
                          COUNT(d.answer_seq), COUNT(f.seq),
                          SUM(CASE WHEN f.rating='down' AND f.reason='metric' THEN 1 ELSE 0 END)
                        FROM hint_decision d LEFT JOIN answer_feedback f
                          ON f.tenant=d.tenant AND f.session_id=d.session_id AND f.seq=d.answer_seq
                        WHERE d.tenant=? AND d.happened_at>=?
                        GROUP BY d.mode ORDER BY d.mode
                        """)
                .params(tenant, Timestamp.from(clock.instant().minus(30, ChronoUnit.DAYS)))
                .query((rs, n) ->
                        new Counts(
                                Mode.valueOf(rs.getString(1)),
                                rs.getLong(2),
                                rs.getLong(3),
                                rs.getLong(4),
                                rs.getLong(5),
                                rs.getLong(6),
                                rs.getLong(7),
                                rs.getLong(8)))
                .list();
    }
}
