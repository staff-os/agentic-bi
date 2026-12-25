package io.staffos.app.intelligence;

import io.staffos.agent.AgentService;
import io.staffos.agent.DatasetChoices;
import io.staffos.agent.DatasetChoices.Mode;
import io.staffos.agent.DatasetPicker.Decision;
import io.staffos.agent.DatasetPicker.Status;
import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.app.config.DatasetChoiceSettings;
import io.staffos.app.intelligence.AutomationAdmissions.Capability;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 自动选数据集按租户切换，任何实例在下一次问数时读取同一份设置。统计只记录判断的类别。 */
@Service
public class DatasetChoiceRuntime implements DatasetChoices.Control {
    private static final Logger LOG = LoggerFactory.getLogger(DatasetChoiceRuntime.class);

    /** 用户在几份数据里点选了一份，或限定一份数据重问。 */
    private static final String CHOSEN = "CHOSEN";

    /** 系统自动选用之后，用户换成了另一份。 */
    private static final String SWITCHED = "SWITCHED";

    private final JdbcClient db;
    private final Clock clock;
    private final DatasetChoiceSettings settings;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;

    public DatasetChoiceRuntime(
            JdbcClient db,
            Clock clock,
            DatasetChoiceSettings settings,
            JsonMapper json,
            ApplicationEventPublisher events) {
        this.db = db;
        this.clock = clock;
        this.settings = settings;
        this.json = json;
        this.events = events;
    }

    /** 启动时接入问数服务。 */
    @Autowired
    void serve(AgentService agent) {
        agent.choosing(this);
    }

    /**
     * 近 30 天的统计。
     *
     * @param checks 介入次数，不含用户的点选
     * @param picked 自动选用，影子模式下是本来会选用的次数
     * @param asked 请用户选择
     * @param switched 自动选用之后被用户换掉的次数
     */
    public record ChoiceCounts(Mode mode, long checks, long picked, long asked, long switched) {}

    public record ChoiceView(
            boolean canManage,
            Mode mode,
            long revision,
            @Nullable String actor,
            @Nullable Instant changedAt,
            List<ChoiceCounts> counts) {}

    public record ChoiceChange(@Nullable Long revision, @Nullable Mode mode) {}

    record Setting(long revision, Mode mode, @Nullable String actor, @Nullable Instant changedAt) {}

    Setting current(String tenant) {
        return db.sql(
                        """
                        SELECT revision, mode, actor, changed_at FROM dataset_choice_mode
                        WHERE tenant=? ORDER BY revision DESC LIMIT 1
                        """)
                .param(tenant)
                .query((rs, n) ->
                        new Setting(
                                rs.getLong(1),
                                Mode.valueOf(rs.getString(2)),
                                rs.getString(3),
                                rs.getTimestamp(4).toInstant()))
                .optional()
                .orElseGet(() -> new Setting(0, settings.mode(), null, null));
    }

    @Override
    public Mode mode(String tenant) {
        return current(tenant).mode();
    }

    public ChoiceView view(Scope scope) {
        Setting s = current(scope.tenant());
        return new ChoiceView(
                scope.isAdmin(),
                s.mode(),
                s.revision(),
                s.actor(),
                s.changedAt(),
                counts(scope.tenant()));
    }

    public ChoiceView change(Scope scope, ChoiceChange change) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅租户管理员可以切换自动选数据集的模式");
        }
        Long revision = change.revision();
        Mode mode = change.mode();
        if (revision == null || mode == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择模式并提供当前版本");
        }
        Setting latest = current(scope.tenant());
        if (revision != latest.revision()) {
            throw conflict();
        }
        if (mode == latest.mode()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "已经是这个模式");
        }
        write(scope.tenant(), revision, mode, scope.userId());
        return view(scope);
    }

    /** 写入下一个版本。准入服务启用、停用和自动退回时也走这里，实际模式只有这一处。 */
    void write(String tenant, long revision, Mode mode, String actor) {
        try {
            db.sql(
                            """
                            INSERT INTO dataset_choice_mode(tenant,revision,mode,actor,changed_at)
                            VALUES(?,?,?,?,?)
                            """)
                    .params(
                            tenant,
                            revision + 1,
                            mode.name(),
                            actor,
                            Timestamp.from(clock.instant()))
                    .update();
        } catch (DuplicateKeyException e) {
            throw conflict();
        }
    }

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "模式已被其他人修改，请刷新后重试");
    }

    /** 会话中最近一次判断。 */
    private record Last(long seq, Mode mode, String decision, boolean compared) {
        private boolean picked(Mode m) {
            return mode == m && "PICKED".equals(decision) && !compared;
        }
    }

    private Optional<Last> last(String session, long before) {
        return db.sql(
                        """
                        SELECT seq, mode, decision, agreed FROM dataset_choice_decision
                        WHERE session_id=? AND seq<? ORDER BY seq DESC LIMIT 1
                        """)
                .params(session, before)
                .query((rs, n) ->
                        new Last(
                                rs.getLong(1),
                                Mode.valueOf(rs.getString(2)),
                                rs.getString(3),
                                rs.getObject(4) != null))
                .optional();
    }

    @Override
    public boolean comparable(String sessionId, String question) {
        return last(sessionId, Long.MAX_VALUE)
                .filter(p -> p.picked(Mode.SHADOW))
                .filter(p -> askedBack(sessionId, p.seq()))
                .filter(p -> same(question, asked(sessionId, p.seq())))
                .isPresent();
    }

    /** 那一次系统仍然反问了用户。已经直接回答的不比较，用户只是换一份数据再看。 */
    private boolean askedBack(String session, long seq) {
        return db.sql("SELECT type FROM session_event WHERE session_id=? AND seq=?")
                .params(session, seq)
                .query(String.class)
                .optional()
                .filter(EventType.CLARIFICATION::equals)
                .isPresent();
    }

    /** 某条回复所回答的问题，从会话中读取，不另外保存。 */
    private String asked(String session, long seq) {
        return db.sql(
                        """
                        SELECT payload FROM session_event
                        WHERE session_id=? AND seq<? AND type=? ORDER BY seq DESC LIMIT 1
                        """)
                .params(session, seq, EventType.USER_MESSAGE)
                .query(String.class)
                .optional()
                .map(p -> json.readTree(p).path("text").asString(""))
                .orElse("");
    }

    private static boolean same(String a, String b) {
        String left = plain(a);
        return !left.isEmpty() && left.equals(plain(b));
    }

    private static String plain(String text) {
        return text.replaceAll("[\\s?？。！!]", "");
    }

    @Override
    public void observe(SessionEvent reply, Mode mode, Decision decision, @Nullable String chosen) {
        String kind = decision.status().name();
        boolean switched = false;
        if (chosen != null) {
            Last before = last(reply.sessionId(), reply.seq()).orElse(null);
            switched = before != null && before.picked(Mode.ACTIVE);
            kind = switched ? SWITCHED : CHOSEN;
            if (switched) {
                settle(reply.sessionId(), before.seq(), false);
            } else if (before != null
                    && before.picked(Mode.SHADOW)
                    && decision.status() == Status.PICKED
                    && askedBack(reply.sessionId(), before.seq())
                    && same(
                            asked(reply.sessionId(), reply.seq()),
                            asked(reply.sessionId(), before.seq()))) {
                boolean agreed = decision.able().getFirst().key().equals(chosen);
                settle(reply.sessionId(), before.seq(), agreed);
            }
        }
        db.sql(
                        """
                        INSERT INTO dataset_choice_decision(tenant,session_id,seq,mode,decision,happened_at)
                        SELECT tenant,id,?,?,?,? FROM chat_session WHERE id=?
                        """)
                .params(
                        reply.seq(),
                        mode.name(),
                        kind,
                        Timestamp.from(reply.at()),
                        reply.sessionId())
                .update();
        if (switched) {
            disputed(reply.sessionId());
        }
    }

    private void settle(String session, long seq, boolean agreed) {
        db.sql("UPDATE dataset_choice_decision SET agreed=? WHERE session_id=? AND seq=?")
                .params(agreed, session, seq)
                .update();
    }

    /** 选用被换掉后检查是否需要退回。检查失败不影响已经给出的回答。 */
    private void disputed(String session) {
        try {
            db.sql("SELECT tenant FROM chat_session WHERE id=?")
                    .param(session)
                    .query(String.class)
                    .optional()
                    .ifPresent(t ->
                            events.publishEvent(
                                    new AutomationDisputed(t, Capability.DATASET_CHOICE)));
        } catch (RuntimeException e) {
            LOG.warn("自动选数据集的退回检查没有完成", e);
        }
    }

    private List<ChoiceCounts> counts(String tenant) {
        return db.sql(
                        """
                        SELECT mode,
                          SUM(CASE WHEN decision IN ('CHOSEN','SWITCHED') THEN 0 ELSE 1 END),
                          SUM(CASE WHEN decision='PICKED' THEN 1 ELSE 0 END),
                          SUM(CASE WHEN decision='SEVERAL' THEN 1 ELSE 0 END),
                          SUM(CASE WHEN decision='SWITCHED' THEN 1 ELSE 0 END)
                        FROM dataset_choice_decision WHERE tenant=? AND happened_at>=?
                        GROUP BY mode ORDER BY mode
                        """)
                .params(tenant, Timestamp.from(clock.instant().minus(30, ChronoUnit.DAYS)))
                .query((rs, n) ->
                        new ChoiceCounts(
                                Mode.valueOf(rs.getString(1)),
                                rs.getLong(2),
                                rs.getLong(3),
                                rs.getLong(4),
                                rs.getLong(5)))
                .list();
    }
}
