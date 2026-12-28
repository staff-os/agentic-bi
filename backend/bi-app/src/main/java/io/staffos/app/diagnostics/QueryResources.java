package io.staffos.app.diagnostics;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** 本租户管理员可查看匿名任务类别和资源占用，不读取调度队列中的其他租户。 */
@Service
public class QueryResources {
    private final JdbcClient db;
    private final FairQueries scheduler;
    private final QueryTickets tickets;

    public QueryResources(JdbcClient db, FairQueries scheduler, QueryTickets tickets) {
        this.db = db;
        this.scheduler = scheduler;
        this.tickets = tickets;
    }

    public record ResourceSnapshot(
            Instant until,
            int tenantLimit,
            int queueLimit,
            long timeoutMs,
            int running,
            int waiting,
            List<ResourceKind> usage,
            List<QueryTicket> recent) {}

    public record ResourceKind(
            String kind,
            long total,
            long completed,
            long failed,
            long rejected,
            long timedOut,
            long cancelled,
            long waitedMs,
            long activeMs,
            long rows) {}

    public record QueryTicket(
            String ticket,
            String kind,
            String state,
            boolean stopping,
            Instant at,
            long waitMs,
            long runMs,
            long rows) {}

    private static void admin(Scope scope) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅管理员可查看查询资源");
        }
    }

    public ResourceSnapshot read(Scope scope) {
        admin(scope);
        Instant now = Instant.now();
        Timestamp from = Timestamp.from(now.minus(Duration.ofDays(1)));
        var summary =
                db.sql(
                                """
                                SELECT kind,COUNT(*),SUM(CASE WHEN state='DONE' THEN 1 ELSE 0 END),
                                 SUM(CASE WHEN state IN ('FAILED','LOST','UNAVAILABLE') THEN 1 ELSE 0 END),
                                 SUM(CASE WHEN state='REJECTED' THEN 1 ELSE 0 END),
                                 SUM(CASE WHEN state IN ('TIMEOUT','QUEUE_TIMEOUT') THEN 1 ELSE 0 END),
                                 SUM(CASE WHEN state='CANCELLED' THEN 1 ELSE 0 END),SUM(wait_ms),SUM(run_ms),SUM(fetched)
                                FROM query_ticket WHERE tenant=? AND submitted>=? GROUP BY kind ORDER BY kind
                                """)
                        .params(scope.tenant(), from)
                        .query((r, n) ->
                                new ResourceKind(
                                        r.getString(1),
                                        r.getLong(2),
                                        r.getLong(3),
                                        r.getLong(4),
                                        r.getLong(5),
                                        r.getLong(6),
                                        r.getLong(7),
                                        r.getLong(8),
                                        r.getLong(9),
                                        r.getLong(10)))
                        .list();
        var live =
                db.sql(
                                """
                                SELECT COUNT(CASE WHEN state='RUNNING' THEN 1 END),COUNT(CASE WHEN state='WAITING' THEN 1 END)
                                FROM query_ticket WHERE tenant=? AND state IN ('WAITING','RUNNING') AND expires>?
                                """)
                        .params(scope.tenant(), Timestamp.from(now))
                        .query((r, n) -> new int[] {r.getInt(1), r.getInt(2)})
                        .single();
        var recent =
                db.sql(
                                """
                                SELECT ticket,kind,state,stop_requested,submitted,wait_ms,run_ms,fetched,admitted,expires
                                FROM query_ticket WHERE tenant=? AND submitted>=?
                                ORDER BY CASE WHEN state IN ('WAITING','RUNNING') THEN 0 ELSE 1 END,position_no DESC LIMIT 30
                                """)
                        .params(scope.tenant(), from)
                        .query((r, n) -> {
                            String state = r.getString(3);
                            var at = r.getTimestamp(5).toInstant();
                            long wait = r.getLong(6);
                            long run = r.getLong(7);
                            Instant expiry = r.getTimestamp(10).toInstant();
                            if ("WAITING".equals(state)) {
                                wait =
                                        QueryTickets.elapsed(
                                                at, now.isBefore(expiry) ? now : expiry);
                                if (!now.isBefore(expiry)) {
                                    state = "QUEUE_TIMEOUT";
                                }
                            } else if ("RUNNING".equals(state)) {
                                run = QueryTickets.elapsed(r.getTimestamp(9).toInstant(), now);
                                if (!now.isBefore(expiry)) {
                                    state = "LOST";
                                }
                            }
                            return new QueryTicket(
                                    r.getString(1),
                                    r.getString(2),
                                    state,
                                    r.getBoolean(4),
                                    at,
                                    wait,
                                    run,
                                    r.getLong(8));
                        })
                        .list();
        var p = scheduler.policy;
        return new ResourceSnapshot(
                now, p.tenant(), p.tenantQueue(), p.waitMs(), live[0], live[1], summary, recent);
    }

    public void cancel(Scope scope, UUID id) {
        admin(scope);
        if (!tickets.cancel(scope.tenant(), id.toString())) {
            throw new BiException(ErrorCode.NOT_FOUND, "未找到可取消的任务，请刷新后重试");
        }
        scheduler.signal(id.toString());
    }
}
