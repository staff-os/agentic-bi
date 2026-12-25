package io.staffos.app.store;

import io.staffos.app.store.ExternalSnapshots.Reason;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 每个外部快照最近一次刷新的结果，随数据源删除。 */
@Component
class SnapshotRuns {
    private final JdbcClient jdbc;

    SnapshotRuns(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 最近一次刷新。
     *
     * @param attemptedAt 刷新时间
     * @param succeededAt 最近一次成功的时间
     * @param failingSince 本轮连续失败开始的时间，成功后清空
     * @param failures 连续失败次数
     * @param automatic 由定时任务触发
     * @param reason 失败原因，成功时为空
     */
    record Run(
            Instant attemptedAt,
            @Nullable Instant succeededAt,
            @Nullable Instant failingSince,
            int failures,
            boolean automatic,
            @Nullable Reason reason) {

        static Run succeeded(Instant at, boolean automatic) {
            return new Run(at, at, null, 0, automatic, null);
        }

        static Run failed(@Nullable Run previous, Instant at, boolean automatic, Reason reason) {
            Instant since = previous == null ? null : previous.failingSince();
            return new Run(
                    at,
                    previous == null ? null : previous.succeededAt(),
                    since == null ? at : since,
                    previous == null ? 1 : previous.failures() + 1,
                    automatic,
                    reason);
        }
    }

    Optional<Run> find(String key) {
        return jdbc.sql(
                        "SELECT attempted_at,succeeded_at,failing_since,failures,automatic,reason"
                                + " FROM snapshot_refresh WHERE ds_key=?")
                .param(key)
                .query(SnapshotRuns::run)
                .optional();
    }

    void save(String key, Run r) {
        Reason reason = r.reason();
        Object[] values = {
            Timestamp.from(r.attemptedAt()),
            timestamp(r.succeededAt()),
            timestamp(r.failingSince()),
            r.failures(),
            r.automatic(),
            reason == null ? null : reason.name(),
            key
        };
        int n =
                jdbc.sql(
                                "UPDATE snapshot_refresh SET"
                                    + " attempted_at=?,succeeded_at=?,failing_since=?,failures=?,automatic=?,reason=?"
                                    + " WHERE ds_key=?")
                        .params(values)
                        .update();
        if (n > 0) {
            return;
        }
        try {
            jdbc.sql(
                            "INSERT INTO"
                                + " snapshot_refresh(attempted_at,succeeded_at,failing_since,failures,automatic,reason,ds_key)"
                                + " VALUES(?,?,?,?,?,?,?)")
                    .params(values)
                    .update();
        } catch (DataIntegrityViolationException ignored) {
            /* 数据源刚被删除，或另一次刷新已先写入结果 */
        }
    }

    private static Run run(ResultSet rs, int row) throws SQLException {
        String reason = rs.getString("reason");
        return new Run(
                rs.getTimestamp("attempted_at").toInstant(),
                instant(rs.getTimestamp("succeeded_at")),
                instant(rs.getTimestamp("failing_since")),
                rs.getInt("failures"),
                rs.getBoolean("automatic"),
                reason == null ? null : Reason.valueOf(reason));
    }

    private static @Nullable Timestamp timestamp(@Nullable Instant at) {
        return at == null ? null : Timestamp.from(at);
    }

    private static @Nullable Instant instant(@Nullable Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
