package io.staffos.query.exec;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.OperationContext;
import io.staffos.common.OperationContext.Stage;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapperResultSetExtractor;

/**
 * JDBC executor over named connection pools. Dates become ISO strings and decimals become doubles,
 * so results serialize the same everywhere.
 */
public final class JdbcQueryExecutor implements QueryExecutor {
    private static final System.Logger LOG = System.getLogger(JdbcQueryExecutor.class.getName());

    /** The most characters shown of a long text. */
    private static final int MAX_TEXT = 4000;

    private static final java.util.regex.Pattern DRIVER_CLASS =
            java.util.regex.Pattern.compile("^(?:microsoft|oracle)\\.sql\\.");

    private final Function<String, Optional<DataSource>> dataSources;
    private final QueryMeasurements measurements;
    private final @Nullable QueryScheduler scheduler;

    /** Fixed pools by data source key. */
    public JdbcQueryExecutor(Map<String, DataSource> dataSources) {
        Map<String, DataSource> copy = Map.copyOf(dataSources);
        this.dataSources = key -> Optional.ofNullable(copy.get(key));
        this.measurements = new QueryMeasurements(ObservationRegistry.NOOP);
        this.scheduler = null;
    }

    /** Pools looked up per query, so data sources can be added and changed at runtime. */
    public JdbcQueryExecutor(Function<String, Optional<DataSource>> dataSources) {
        this(dataSources, ObservationRegistry.NOOP);
    }

    public JdbcQueryExecutor(
            Function<String, Optional<DataSource>> dataSources, ObservationRegistry observations) {
        this(dataSources, observations, null);
    }

    public JdbcQueryExecutor(
            Function<String, Optional<DataSource>> dataSources,
            ObservationRegistry observations,
            @Nullable QueryScheduler scheduler) {
        this.scheduler = scheduler;
        this.dataSources = dataSources;
        this.measurements = new QueryMeasurements(observations);
    }

    @Override
    public RowSet execute(
            String dataSource, String sql, List<Object> params, Duration timeout, int maxRows) {
        return execute(dataSource, sql, params, timeout, maxRows, false, null);
    }

    @Override
    public RowSet exact(
            String source, String sql, List<Object> params, Duration timeout, int maxRows) {
        return execute(source, sql, params, timeout, maxRows, true, null);
    }

    @Override
    public RowSet scoped(
            String tenant,
            QueryScheduler.Kind kind,
            String source,
            String sql,
            List<Object> params,
            Duration timeout,
            int maxRows,
            boolean exact) {
        if (scheduler == null) {
            return QueryExecutor.super.scoped(
                    tenant, kind, source, sql, params, timeout, maxRows, exact);
        }
        return scheduler.schedule(
                tenant,
                kind,
                timeout,
                (remaining, stop) -> execute(source, sql, params, remaining, maxRows, exact, stop));
    }

    private RowSet execute(
            String dataSource,
            String sql,
            List<Object> params,
            Duration timeout,
            int maxRows,
            boolean exact,
            QueryScheduler.@Nullable Stop stop) {
        var connection = measurements.begin(Stage.CONNECT);
        try {
            DataSource ds =
                    dataSources
                            .apply(dataSource)
                            .orElseThrow(() ->
                                    new BiException(
                                            ErrorCode.NOT_FOUND,
                                            "No connection pool for data source " + dataSource));
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            jdbc.setQueryTimeout((int) Math.max(1, timeout.toSeconds()));
            jdbc.setMaxRows(maxRows);
            List<String> columns = new ArrayList<>();
            try {
                List<Map<String, Object>> rows =
                        jdbc.query(
                                c -> {
                                    // JdbcTemplate 在拿到事务连接后调用，连接计时不含预编译或取数。
                                    connection.finish("ok");
                                    return c.prepareStatement(sql);
                                },
                                ps -> {
                                    if (stop != null) {
                                        stop.attach(ps);
                                    }
                                    if ((stop != null && stop.cancelled())
                                            || Thread.currentThread().isInterrupted()) {
                                        cancelQuietly(ps);
                                        throw new SQLException(
                                                "Query interrupted before execution");
                                    }
                                    for (int i = 0; i < params.size(); i++) {
                                        Object p = params.get(i);
                                        ps.setObject(
                                                i + 1,
                                                p instanceof java.time.LocalDate d
                                                        ? java.sql.Date.valueOf(d)
                                                        : p);
                                    }
                                },
                                new RowMapperResultSetExtractor<>((rs, n) -> {
                                    if ((stop != null && stop.cancelled())
                                            || Thread.currentThread().isInterrupted()) {
                                        cancelQuietly(rs.getStatement());
                                        throw new SQLException("Query interrupted during fetch");
                                    }
                                    return row(rs, columns, exact);
                                }));
                return new RowSet(columns, rows);
            } catch (QueryTimeoutException e) {
                throw timeout(timeout, e);
            } catch (DataAccessException e) {
                Throwable root = e.getMostSpecificCause();
                if (root instanceof SQLTimeoutException
                        || root instanceof SQLException s && "57014".equals(s.getSQLState())) {
                    throw timeout(timeout, e);
                }
                LOG.log(
                        System.Logger.Level.ERROR,
                        "查询执行失败，数据库错误类型 {0}",
                        e.getClass().getSimpleName());
                throw new BiException(ErrorCode.INTERNAL, "查询执行失败，请检查数据源状态或稍后重试", e);
            }
        } catch (RuntimeException ex) {
            connection.finish(OperationContext.failure(ex));
            throw ex;
        }
    }

    private static void cancelQuietly(Statement stmt) {
        if (stmt == null) {
            return;
        }
        try {
            stmt.cancel();
        } catch (SQLException ignored) {
            // Driver may not support statement cancellation.
        }
    }

    private static BiException timeout(Duration timeout, Exception e) {
        return new BiException(
                ErrorCode.QUERY_TIMEOUT,
                "Query exceeded " + timeout.toSeconds() + "s; narrow the range",
                e);
    }

    private static Map<String, Object> row(ResultSet rs, List<String> columns, boolean exact)
            throws SQLException {
        ResultSetMetaData md = rs.getMetaData();
        if (columns.isEmpty()) {
            for (int i = 1; i <= md.getColumnCount(); i++) {
                columns.add(md.getColumnLabel(i).toLowerCase(java.util.Locale.ROOT));
            }
        }
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 1; i <= md.getColumnCount(); i++) {
            Object v = rs.getObject(i);
            // A DATE of Oracle comes as a timestamp; without a time of day it is a date after all.
            if (v instanceof java.sql.Timestamp t
                    && "DATE".equals(md.getColumnTypeName(i))
                    && t.toLocalDateTime().toLocalTime().equals(java.time.LocalTime.MIDNIGHT)) {
                v = t.toLocalDateTime().toLocalDate();
            } else if (v instanceof java.sql.Clob c) {
                int len = (int) Math.min(MAX_TEXT, c.length());
                v = len <= 0 ? "" : c.getSubString(1, len);
            }
            row.put(columns.get(i - 1), exact && v instanceof BigDecimal ? v : normalize(v));
        }
        return row;
    }

    private static Object normalize(Object v) {
        if (v instanceof BigDecimal b) {
            return b.doubleValue();
        }
        if (v instanceof java.sql.Date d) {
            return d.toLocalDate().toString();
        }
        if (v instanceof java.sql.Timestamp t) {
            return t.toLocalDateTime().toString();
        }
        if (v instanceof java.time.LocalDate d) {
            return d.toString();
        }
        if (v instanceof LocalDateTime t) {
            return t.toString();
        }
        if (v instanceof OffsetDateTime t) {
            return t.toLocalDateTime().toString();
        }
        if (v instanceof ZonedDateTime t) {
            return t.toLocalDateTime().toString();
        }
        // The drivers' own classes for times with a zone have no place in a result either.
        if (v instanceof UUID || v != null && DRIVER_CLASS.matcher(v.getClass().getName()).find()) {
            return v.toString();
        }
        return v;
    }
}
