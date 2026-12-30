package io.staffos.app.intelligence;

import io.staffos.agent.nlq.MultilingualQueries.Mode;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 试点只影响新增路径。所有实例按当前租户读取，回退不改动发布过的业务定义。 */
@Service
public class QueryPilots {
    public record PilotSettings(
            long revision,
            Mode language,
            boolean multiFact,
            boolean temporal,
            @org.jspecify.annotations.Nullable Mode businessChatMode) {
        public PilotSettings(long revision, Mode language, boolean multiFact, boolean temporal) {
            this(revision, language, multiFact, temporal, null);
        }
    }

    private final JdbcClient db;

    public QueryPilots(JdbcClient db) {
        this.db = db;
    }

    public PilotSettings current(String tenant) {
        return db.sql(
                        """
                        SELECT revision,language_mode,multi_fact,temporal,business_chat_mode FROM query_pilot_revision
                        WHERE tenant=? ORDER BY revision DESC LIMIT 1
                        """)
                .param(tenant)
                .query((r, i) ->
                        new PilotSettings(
                                r.getLong(1),
                                Mode.valueOf(r.getString(2)),
                                r.getBoolean(3),
                                r.getBoolean(4),
                                Mode.valueOf(r.getString(5))))
                .optional()
                .orElse(new PilotSettings(0, Mode.OFF, false, false, Mode.OFF));
    }

    @Transactional
    public PilotSettings update(Scope scope, PilotSettings change) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅租户管理员可以修改问数试点");
        }
        if (change.language() == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择多语言模式");
        }
        var previous = current(scope.tenant());
        if (change.revision() != previous.revision()) {
            throw OntologyPaths.changed();
        }
        long next = change.revision() + 1;
        var chat =
                change.businessChatMode() == null
                        ? previous.businessChatMode()
                        : change.businessChatMode();
        try {
            db.sql(
                            """
                            INSERT INTO query_pilot_revision(tenant,revision,language_mode,multi_fact,temporal,operator_id,business_chat_mode)
                            VALUES(?,?,?,?,?,?,?)
                            """)
                    .params(
                            scope.tenant(),
                            next,
                            change.language().name(),
                            change.multiFact(),
                            change.temporal(),
                            scope.userId(),
                            java.util.Objects.requireNonNull(chat).name())
                    .update();
        } catch (DuplicateKeyException changed) {
            throw OntologyPaths.changed();
        }
        return new PilotSettings(
                next, change.language(), change.multiFact(), change.temporal(), chat);
    }
}
