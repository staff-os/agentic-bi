package io.staffos.app.intelligence;

import io.staffos.agent.AgentService;
import io.staffos.agent.DatasetChoices;
import io.staffos.agent.DatasetChoices.Mode;
import io.staffos.agent.DatasetPicker.Decision;
import io.staffos.agent.event.SessionEvent;
import io.staffos.app.config.DatasetChoiceSettings;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** 自动选数据集按租户切换，任何实例在下一次问数时读取同一份设置。统计只记录判断的类别。 */
@Service
public class DatasetChoiceRuntime implements DatasetChoices.Control {
    /** 用户在几份数据里点选了一份。 */
    private static final String CHOSEN = "CHOSEN";

    /** 系统自动选用之后，用户换成了另一份。 */
    private static final String SWITCHED = "SWITCHED";

    private final JdbcClient db;
    private final Clock clock;
    private final DatasetChoiceSettings settings;

    public DatasetChoiceRuntime(JdbcClient db, Clock clock, DatasetChoiceSettings settings) {
        this.db = db;
        this.clock = clock;
        this.settings = settings;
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

    private record Setting(
            long revision, Mode mode, @Nullable String actor, @Nullable Instant changedAt) {}

    private Setting current(String tenant) {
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
        try {
            db.sql(
                            """
                            INSERT INTO dataset_choice_mode(tenant,revision,mode,actor,changed_at)
                            VALUES(?,?,?,?,?)
                            """)
                    .params(
                            scope.tenant(),
                            revision + 1,
                            mode.name(),
                            scope.userId(),
                            Timestamp.from(clock.instant()))
                    .update();
        } catch (DuplicateKeyException e) {
            throw conflict();
        }
        return view(scope);
    }

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "模式已被其他人修改，请刷新后重试");
    }

    @Override
    public void observe(SessionEvent reply, Mode mode, Decision decision, boolean chosen) {
        String kind = decision.status().name();
        if (chosen) {
            kind = "PICKED".equals(last(reply)) ? SWITCHED : CHOSEN;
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
    }

    private String last(SessionEvent reply) {
        return db.sql(
                        """
                        SELECT decision FROM dataset_choice_decision
                        WHERE session_id=? AND seq<? ORDER BY seq DESC LIMIT 1
                        """)
                .params(reply.sessionId(), reply.seq())
                .query(String.class)
                .optional()
                .orElse("");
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
