package io.staffos.query.exec;

import java.time.Duration;
import java.util.List;

/** Runs SQL on a data source with a timeout and a row cap. */
public interface QueryExecutor {

    /**
     * Executes a read-only statement.
     *
     * @param dataSource data source key
     * @param sql SQL with ? placeholders
     * @param params bind parameters
     * @param timeout statement timeout
     * @param maxRows rows to fetch at most
     */
    RowSet execute(
            String dataSource, String sql, List<Object> params, Duration timeout, int maxRows);

    /** 实际执行前保留调用者的租户。非生产的直接执行器仍可按原接口工作。 */
    default RowSet scoped(
            String tenant,
            QueryScheduler.Kind kind,
            String source,
            String sql,
            List<Object> params,
            Duration timeout,
            int maxRows,
            boolean exact) {
        return exact
                ? exact(source, sql, params, timeout, maxRows)
                : execute(source, sql, params, timeout, maxRows);
    }

    /** 对账时保留数据库返回的十进制原精度。 */
    default RowSet exact(
            String source, String sql, List<Object> params, Duration timeout, int maxRows) {
        return execute(source, sql, params, timeout, maxRows);
    }

    /**
     * A token that changes when the data source's data changes; part of cache keys. The default
     * changes every hour, which bounds staleness when no better signal exists.
     */
    default String dataVersion(String dataSource) {
        return String.valueOf(System.currentTimeMillis() / 3_600_000L);
    }
}
