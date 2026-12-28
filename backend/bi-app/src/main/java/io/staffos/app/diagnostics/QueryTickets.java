package io.staffos.app.diagnostics;

import io.staffos.query.exec.QueryScheduler.Kind;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 以同一元数据库为调度域。所有节点以同一行锁判断全局名额，等待者不占仓库连接。 */
@Component
public class QueryTickets {
    private final JdbcClient db;
    private final TransactionTemplate transaction;

    public QueryTickets(JdbcClient db, PlatformTransactionManager manager) {
        this.db = db;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setTimeout(5);
    }

    record Policy(int global, int tenant, int queue, int tenantQueue, long waitMs) {
        Policy {
            if (global < 1
                    || global > 10000
                    || tenant < 1
                    || tenant > global
                    || queue < 0
                    || queue > 10000
                    || tenantQueue < 0
                    || tenantQueue > queue
                    || waitMs < 1
                    || waitMs > 120000) {
                throw new IllegalArgumentException("查询资源并发或队列参数超出范围");
            }
        }
    }

    record Job(String ticket, String tenant, Kind kind, Instant submitted, long budgetMs) {}

    private record Candidate(String ticket, String tenant, long turn, long position) {}

    private record Queue(
            Map<String, Integer> running,
            Map<String, Integer> waiting,
            Map<String, Candidate> heads,
            int used,
            int pending) {
        boolean available(String tenant, Policy config) {
            return used < config.global() && running.getOrDefault(tenant, 0) < config.tenant();
        }

        boolean full(String tenant, Policy config) {
            return pending >= config.queue()
                    || waiting.getOrDefault(tenant, 0) >= config.tenantQueue();
        }

        boolean first(String id, Policy config) {
            return heads.values().stream()
                    .filter(c -> available(c.tenant(), config))
                    .min(
                            Comparator.comparingLong(Candidate::turn)
                                    .thenComparingLong(Candidate::position))
                    .map(c -> c.ticket().equals(id))
                    .orElse(false);
        }
    }

    private Queue queue() {
        Map<String, Integer> running = new HashMap<>();
        Map<String, Integer> waiting = new HashMap<>();
        Map<String, Candidate> heads = new HashMap<>();
        db.sql(
                        """
                        SELECT q.ticket,q.tenant,q.state,q.position_no,l.last_turn
                        FROM query_ticket q LEFT JOIN query_lane l ON q.tenant=l.tenant
                        WHERE q.state IN ('RUNNING','WAITING') ORDER BY q.position_no
                        """)
                .query(rs -> {
                    String tenant = rs.getString(2);
                    if ("RUNNING".equals(rs.getString(3))) {
                        running.merge(tenant, 1, Integer::sum);
                    } else {
                        waiting.merge(tenant, 1, Integer::sum);
                        heads.putIfAbsent(
                                tenant,
                                new Candidate(
                                        rs.getString(1), tenant, rs.getLong(5), rs.getLong(4)));
                    }
                });
        return new Queue(
                running,
                waiting,
                heads,
                running.values().stream().mapToInt(Integer::intValue).sum(),
                waiting.values().stream().mapToInt(Integer::intValue).sum());
    }

    String acquire(Job job, Policy config, boolean first) {
        return Objects.requireNonNull(
                transaction.execute(tx -> {
                    long turn =
                            db.sql(
                                            "SELECT turn_no FROM query_dispatch WHERE singleton=1"
                                                    + " FOR UPDATE")
                                    .query(Long.class)
                                    .single();
                    Instant now = Instant.now();
                    expire(now);
                    Instant cutoff =
                            job.submitted().plusMillis(Math.min(job.budgetMs(), config.waitMs()));
                    if (!first) {
                        String current =
                                db.sql("SELECT state FROM query_ticket WHERE ticket=? AND tenant=?")
                                        .params(job.ticket(), job.tenant())
                                        .query(String.class)
                                        .single();
                        if (!"WAITING".equals(current)) {
                            return current;
                        }
                    }
                    Queue q = queue();
                    boolean immediate =
                            first
                                    && q.available(job.tenant(), config)
                                    && q.heads.values().stream()
                                            .noneMatch(c -> q.available(c.tenant(), config));
                    boolean admit = immediate || !first && q.first(job.ticket(), config);
                    String state =
                            now.isAfter(cutoff)
                                    ? "QUEUE_TIMEOUT"
                                    : admit
                                            ? "RUNNING"
                                            : first && q.full(job.tenant(), config)
                                                    ? "REJECTED"
                                                    : "WAITING";
                    if (first) {
                        db.sql(
                                        """
                                        INSERT INTO query_ticket(ticket,tenant,kind,state,submitted,expires,budget_ms)
                                        VALUES(?,?,?,?,?,?,?)
                                        """)
                                .params(
                                        job.ticket(),
                                        job.tenant(),
                                        job.kind().name(),
                                        state,
                                        Timestamp.from(job.submitted()),
                                        Timestamp.from(cutoff),
                                        job.budgetMs())
                                .update();
                    }
                    if (!"RUNNING".equals(state)) {
                        return state;
                    }
                    int modified =
                            db.sql(
                                            """
                                            UPDATE query_ticket SET state='RUNNING',admitted=?,expires=?,wait_ms=?
                                            WHERE ticket=? AND stop_requested=FALSE AND state IN ('WAITING','RUNNING')
                                            """)
                                    .params(
                                            Timestamp.from(now),
                                            Timestamp.from(now.plusMillis(job.budgetMs() + 60000)),
                                            elapsed(job.submitted(), now),
                                            job.ticket())
                                    .update();
                    if (modified != 1) {
                        return "CANCELLED";
                    }
                    db.sql("UPDATE query_dispatch SET turn_no=? WHERE singleton=1")
                            .param(turn + 1)
                            .update();
                    if (db.sql("UPDATE query_lane SET last_turn=? WHERE tenant=?")
                                    .params(turn + 1, job.tenant())
                                    .update()
                            == 0) {
                        db.sql("INSERT INTO query_lane(tenant,last_turn) VALUES(?,?)")
                                .params(job.tenant(), turn + 1)
                                .update();
                    }
                    return state;
                }));
    }

    static long elapsed(Instant from, Instant to) {
        return Math.max(0, Duration.between(from, to).toMillis());
    }

    private void expire(Instant now) {
        db.sql(
                        """
                        UPDATE query_ticket SET state=CASE WHEN state='RUNNING' THEN 'LOST' ELSE 'QUEUE_TIMEOUT' END,
                            wait_ms=CASE WHEN state='WAITING' THEN budget_ms ELSE wait_ms END
                        WHERE state IN ('WAITING','RUNNING') AND expires<=?
                        """)
                .param(Timestamp.from(now))
                .update();
    }

    /** 取消与完成争抢同一条记录，取消先提交时丢弃尚未返回的查询结果。 */
    boolean finish(Job job, String state, long waited, long run, long rows) {
        return Boolean.TRUE.equals(
                transaction.execute(tx -> {
                    int count =
                            db.sql(
                                            """
                                            UPDATE query_ticket SET state=?,wait_ms=?,run_ms=?,fetched=?
                                            WHERE ticket=? AND tenant=? AND state IN ('RUNNING','WAITING','QUEUE_TIMEOUT','REJECTED')
                                            AND stop_requested=FALSE
                                            """)
                                    .params(state, waited, run, rows, job.ticket(), job.tenant())
                                    .update();
                    if (count > 0) {
                        return true;
                    }
                    db.sql(
                                    """
                                    UPDATE query_ticket SET state='CANCELLED',wait_ms=?,run_ms=?,fetched=?
                                    WHERE ticket=? AND tenant=? AND stop_requested=TRUE
                                    """)
                            .params(waited, run, rows, job.ticket(), job.tenant())
                            .update();
                    return false;
                }));
    }

    /** 驱动不支持取消时，仍在执行的请求续租，不能把它的名额借给其他查询。 */
    void renew(String id) {
        db.sql("UPDATE query_ticket SET expires=? WHERE ticket=? AND state='RUNNING'")
                .params(Timestamp.from(Instant.now().plusSeconds(60)), id)
                .update();
    }

    List<String> cancellations() {
        return db.sql(
                        "SELECT ticket FROM query_ticket WHERE state='RUNNING' AND"
                                + " stop_requested=TRUE")
                .query(String.class)
                .list();
    }

    boolean cancel(String tenant, String id) {
        return db.sql(
                                """
                                UPDATE query_ticket SET stop_requested=TRUE,state=CASE WHEN state='WAITING' THEN 'CANCELLED' ELSE state END
                                WHERE tenant=? AND ticket=? AND state IN ('WAITING','RUNNING') AND stop_requested=FALSE
                                """)
                        .params(tenant, id)
                        .update()
                == 1;
    }

    void clean() {
        expire(Instant.now());
        db.sql("DELETE FROM query_ticket WHERE submitted<? AND state NOT IN ('RUNNING','WAITING')")
                .param(Timestamp.from(Instant.now().minus(Duration.ofDays(2))))
                .update();
    }
}
