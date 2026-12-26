package io.staffos.app.intelligence;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.common.ScopeResolver;
import io.staffos.common.directory.UserDirectory;
import io.staffos.governance.security.LocalAccountStore;
import io.staffos.reconcile.Reconciliation.Comparison;
import io.staffos.reconcile.Reconciliation.Incomplete;
import io.staffos.reconcile.Reconciliation.ReconcileCounts;
import io.staffos.reconcile.Reconciliation.ReconcileDifference;
import io.staffos.reconcile.Reconciliation.RunState;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 各租户独立执行。明细仅在原节点短期保留，读取时按当前权限复查。 */
@Service
public class ReconciliationTasks {
    public record ReconcileRunView(
            String id,
            String specId,
            long rev,
            RunState state,
            int attempt,
            @Nullable String reason,
            @Nullable ReconcileCounts counts,
            List<ReconcileDifference> details,
            Instant createdAt) {}

    public record ReconcileStart(long rev) {}

    public record ReconcileCancel(int expectedAttempt) {}

    private record Job(
            String tenant,
            String id,
            String user,
            String spec,
            long rev,
            String access,
            int attempt,
            RunState state,
            Instant created,
            @Nullable String reason,
            @Nullable ReconcileCounts counts) {}

    private record Detail(Instant expires, List<ReconcileDifference> rows) {}

    private static final int MAX_ATTEMPTS = 3;
    private static final Duration LEASE = Duration.ofMinutes(5);
    private final ConcurrentHashMap<String, Detail> recent = new ConcurrentHashMap<>();
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final ReconciliationBook book;
    private final ReconciliationQueries queries;
    private final UserDirectory directory;
    private final ScopeResolver grants;
    private final LocalAccountStore accounts;

    public ReconciliationTasks(
            JdbcClient db,
            PlatformTransactionManager manager,
            JsonMapper json,
            ReconciliationBook book,
            ReconciliationQueries queries,
            UserDirectory directory,
            ScopeResolver grants,
            LocalAccountStore accounts) {
        this.db = db;
        this.tx = new TransactionTemplate(manager);
        this.json = json;
        this.book = book;
        this.queries = queries;
        this.directory = directory;
        this.grants = grants;
        this.accounts = accounts;
    }

    private Job job(ResultSet rs, int index) throws SQLException {
        var summary = rs.getString("summary");
        return new Job(
                rs.getString("tenant"),
                rs.getString("id"),
                rs.getString("requested_by"),
                rs.getString("spec_id"),
                rs.getLong("spec_rev"),
                rs.getString("access_ref"),
                rs.getInt("attempt"),
                RunState.valueOf(rs.getString("state")),
                rs.getTimestamp("created_at").toInstant(),
                rs.getString("reason"),
                summary == null ? null : json.readValue(summary, ReconcileCounts.class));
    }

    private Job find(Scope scope, String id) {
        return db.sql("SELECT * FROM reconciliation_run WHERE tenant=? AND requested_by=? AND id=?")
                .params(scope.tenant(), scope.userId(), id)
                .query(this::job)
                .optional()
                .orElseThrow(ReconciliationBook::missing);
    }

    private Optional<Job> request(Scope scope, String key) {
        return db.sql(
                        "SELECT * FROM reconciliation_run WHERE tenant=? AND requested_by=? AND"
                                + " request_key=?")
                .params(scope.tenant(), scope.userId(), key)
                .query(this::job)
                .optional();
    }

    public ReconcileRunView start(Scope scope, String id, ReconcileStart start, String key) {
        if (!key.matches("[A-Za-z0-9_.:-]{8,100}")) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请提供有效请求编号");
        }
        var binding = book.authorized(scope, id, start.rev());
        if (request(scope, key).isEmpty()) {
            try {
                db.sql(
                                "INSERT INTO reconciliation_lane(tenant) SELECT ? WHERE NOT"
                                    + " EXISTS(SELECT 1 FROM reconciliation_lane WHERE tenant=?)")
                        .params(scope.tenant(), scope.tenant())
                        .update();
            } catch (DuplicateKeyException duplicate) {
                // 另一个节点刚初始化了本租户的执行槽。
            }
            try {
                db.sql(
                                """
                                INSERT INTO reconciliation_run (tenant,id,spec_id,spec_rev,requested_by,request_key,state,access_ref,attempt,created_at)
                                VALUES (?,?,?,?,?,?,'QUEUED',?,0,?)
                                """)
                        .params(
                                scope.tenant(),
                                Ids.newId("check"),
                                id,
                                start.rev(),
                                scope.userId(),
                                key,
                                binding.access(),
                                Timestamp.from(Instant.now()))
                        .update();
            } catch (DuplicateKeyException duplicate) {
                // 重复请求按唯一键返回原任务。
            }
        }
        var row = request(scope, key).orElseThrow(ReconciliationBook::missing);
        if (!row.spec().equals(id) || row.rev() != start.rev()) {
            throw ReconciliationBook.conflict();
        }
        return view(scope, row.id());
    }

    public ReconcileRunView view(Scope scope, String id) {
        var row = find(scope, id);
        var binding = book.authorized(scope, row.spec(), row.rev());
        if (!binding.access().equals(row.access())) {
            throw ReconciliationBook.missing();
        }
        var detail = recent.get(row.tenant() + "/" + id);
        var rows =
                detail != null && detail.expires().isAfter(Instant.now())
                        ? detail.rows()
                        : List.<ReconcileDifference>of();
        return new ReconcileRunView(
                id,
                row.spec(),
                row.rev(),
                row.state(),
                row.attempt(),
                row.reason(),
                row.counts(),
                rows,
                row.created());
    }

    public List<ReconcileRunView> mine(Scope scope) {
        ReconciliationBook.require(scope);
        var result = new java.util.ArrayList<ReconcileRunView>();
        var ids =
                db.sql(
                                "SELECT id FROM reconciliation_run WHERE tenant=? AND"
                                        + " requested_by=? ORDER BY created_at DESC LIMIT 30")
                        .params(scope.tenant(), scope.userId())
                        .query(String.class)
                        .list();
        for (String id : ids) {
            try {
                var row = view(scope, id);
                result.add(
                        new ReconcileRunView(
                                row.id(),
                                row.specId(),
                                row.rev(),
                                row.state(),
                                row.attempt(),
                                row.reason(),
                                row.counts(),
                                List.of(),
                                row.createdAt()));
            } catch (BiException hidden) {
                // 不列出失去权限或数据批次已过期的记录。
            }
        }
        return List.copyOf(result);
    }

    public ReconcileRunView cancel(Scope scope, String id, ReconcileCancel cancel) {
        var row = find(scope, id);
        view(scope, id);
        tx.executeWithoutResult(status -> {
            int n =
                    db.sql(
                                    """
                                    UPDATE reconciliation_run SET state='CANCELLED',ended_at=?,lease_until=NULL
                                     WHERE tenant=? AND requested_by=? AND id=? AND state IN ('RUNNING','QUEUED') AND attempt=?
                                    """)
                            .params(
                                    Timestamp.from(Instant.now()),
                                    scope.tenant(),
                                    scope.userId(),
                                    id,
                                    cancel.expectedAttempt())
                            .update();
            if (n != 1) {
                throw ReconciliationBook.conflict();
            }
            release(row);
        });
        return view(scope, id);
    }

    private void release(Job job) {
        db.sql(
                        "UPDATE reconciliation_lane SET run_id=NULL,lease_until=NULL WHERE tenant=?"
                                + " AND run_id=?")
                .params(job.tenant(), job.id())
                .update();
    }

    @Scheduled(fixedDelayString = "${bi.reconciliation.tick:PT2S}")
    public void dispatch() {
        var now = Instant.now();
        var rows =
                db.sql(
                                """
                                SELECT r.* FROM reconciliation_run r JOIN reconciliation_lane l ON r.tenant=l.tenant
                                 WHERE (r.state='QUEUED' OR (r.state='RUNNING' AND r.lease_until<?))
                                   AND (l.run_id IS NULL OR l.lease_until<?)
                                 ORDER BY r.created_at LIMIT 32
                                """)
                        .params(Timestamp.from(now), Timestamp.from(now))
                        .query(this::job)
                        .list();
        for (var job : rows) {
            var claim = tx.execute(status -> claim(job, now));
            if (claim != null) {
                Thread.startVirtualThread(() -> execute(claim));
            }
        }
        recent.entrySet().removeIf(e -> !e.getValue().expires().isAfter(now));
    }

    private @Nullable Job claim(Job j, Instant now) {
        var until = Timestamp.from(now.plus(LEASE));
        if (db.sql(
                                """
                                UPDATE reconciliation_lane SET run_id=?,lease_until=? WHERE tenant=? AND (run_id IS NULL OR lease_until<?)
                                """)
                        .params(j.id(), until, j.tenant(), Timestamp.from(now))
                        .update()
                == 0) {
            return null;
        }
        int won =
                db.sql(
                                """
                                UPDATE reconciliation_run SET state='RUNNING',attempt=attempt+1,started_at=?,lease_until=?
                                 WHERE id=? AND tenant=? AND attempt=? AND (state='QUEUED' OR (state='RUNNING' AND lease_until<?))
                                """)
                        .params(
                                Timestamp.from(now),
                                until,
                                j.id(),
                                j.tenant(),
                                j.attempt(),
                                Timestamp.from(now))
                        .update();
        if (won == 0) {
            release(j);
            return null;
        }
        return new Job(
                j.tenant(),
                j.id(),
                j.user(),
                j.spec(),
                j.rev(),
                j.access(),
                j.attempt() + 1,
                RunState.RUNNING,
                j.created(),
                null,
                null);
    }

    private Scope identity(Job j) {
        Scope fresh =
                accounts.findByUsername(j.tenant(), j.user())
                        .map(account -> {
                            if (!account.enabled()) {
                                throw new Incomplete("ACCESS_CHANGED");
                            }
                            return account.scope();
                        })
                        .orElseGet(() ->
                                directory
                                        .find(j.tenant(), j.user())
                                        .orElseThrow(ReconciliationBook::missing)
                                        .scope());
        return grants.resolve(fresh);
    }

    private void stillRunning(Job j) {
        if (db.sql(
                                """
                                SELECT count(*) FROM reconciliation_run WHERE tenant=? AND id=? AND state='RUNNING' AND attempt=? AND lease_until>?
                                """)
                        .params(j.tenant(), j.id(), j.attempt(), Timestamp.from(Instant.now()))
                        .query(Long.class)
                        .single()
                != 1L) {
            throw new Incomplete("CANCELLED");
        }
        if (!book.authorized(identity(j), j.spec(), j.rev()).access().equals(j.access())) {
            throw new Incomplete("ACCESS_CHANGED");
        }
    }

    private void execute(Job j) {
        try {
            if (j.attempt() > MAX_ATTEMPTS) {
                finish(j, RunState.FAILED, "LEASE_EXPIRED", null);
                return;
            }
            var scope = identity(j);
            stillRunning(j);
            var definition = book.get(scope, j.spec(), j.rev()).definition();
            var binding = book.authorized(scope, j.spec(), j.rev());
            var result = queries.compare(definition, scope, binding, () -> stillRunning(j));
            stillRunning(j);
            finish(
                    j,
                    result.state(),
                    result.counts().complete() ? null : "INCOMPLETE_BALANCE",
                    result);
        } catch (Incomplete e) {
            finish(j, RunState.REVIEW_REQUIRED, e.getMessage(), null);
        } catch (BiException e) {
            finish(
                    j,
                    RunState.REVIEW_REQUIRED,
                    e.code() == ErrorCode.QUERY_TIMEOUT ? "TIMEOUT" : "ACCESS_OR_VERSION_CHANGED",
                    null);
        } catch (RuntimeException unavailable) {
            finish(j, RunState.FAILED, "EXECUTION_FAILED", null);
        }
    }

    private void finish(
            Job j, RunState state, @Nullable String reason, @Nullable Comparison result) {
        var now = Instant.now();
        var won =
                tx.execute(status -> {
                    int n =
                            db.sql(
                                            """
                                            UPDATE reconciliation_run SET state=?,reason=?,summary=?,ended_at=?,lease_until=NULL
                                            WHERE tenant=? AND id=? AND state='RUNNING' AND attempt=? AND lease_until>?
                                            """)
                                    .params(
                                            state.name(),
                                            reason,
                                            result == null
                                                    ? null
                                                    : json.writeValueAsString(result.counts()),
                                            Timestamp.from(now),
                                            j.tenant(),
                                            j.id(),
                                            j.attempt(),
                                            Timestamp.from(now))
                                    .update();
                    if (n == 1) {
                        release(j);
                    }
                    return n == 1;
                });
        if (Boolean.TRUE.equals(won) && result != null) {
            if (recent.size() >= 100) {
                recent.keySet().stream().findFirst().ifPresent(recent::remove);
            }
            recent.put(
                    j.tenant() + "/" + j.id(),
                    new Detail(now.plus(Duration.ofMinutes(15)), result.details()));
        }
    }

    @Scheduled(fixedDelayString = "PT24H", initialDelayString = "PT1H")
    public void expire() {
        db.sql("DELETE FROM reconciliation_run WHERE ended_at<?")
                .param(Timestamp.from(Instant.now().minus(Duration.ofDays(90))))
                .update();
    }
}
