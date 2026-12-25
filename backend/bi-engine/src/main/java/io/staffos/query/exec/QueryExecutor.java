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

    /**
     * A token that changes when the data source's data changes; part of cache keys. The default
     * changes every hour, which bounds staleness when no better signal exists.
     */
    default String dataVersion(String dataSource) {
        return String.valueOf(System.currentTimeMillis() / 3_600_000L);
    }
}
