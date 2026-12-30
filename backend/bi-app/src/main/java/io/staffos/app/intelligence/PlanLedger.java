package io.staffos.app.intelligence;

import static io.staffos.app.intelligence.ModelingPlan.conflict;
import static io.staffos.app.intelligence.ModelingPlan.missing;

import io.staffos.app.intelligence.ModelingPlan.DraftResult;
import io.staffos.app.intelligence.ModelingPlan.ResultState;
import io.staffos.app.intelligence.ModelingPlan.StartPlan;
import io.staffos.app.intelligence.ModelingPlan.State;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.modeling.DatabasePlanner.Candidate;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 任务与草稿在同一元库。每项提交检查本次运行标识，旧线程不能覆盖恢复后的进度。 */
@Repository
class PlanLedger {
    private static final String ACTIVE = "state IN ('QUEUED','RUNNING','APPLYING')";
    private static final long LEASE_SECONDS = 90;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final ConcurrentHashMap<String, String> live = new ConcurrentHashMap<>();

    PlanLedger(JdbcClient jdbc, PlatformTransactionManager manager, JsonMapper json) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
        this.json = json;
    }

    record Review(String signature, List<Candidate> candidates) {}

    record Spec(StartPlan request, List<String> tables) {}

    record Job(
            String id,
            String tenant,
            String creator,
            String access,
            String digest,
            String attempt,
            State state,
            boolean cancelled,
            Instant created,
            Instant deadline,
            int completed,
            String message,
            Spec spec,
            Review review,
            List<String> selection,
            List<DraftResult> results) {
        StartPlan request() {
            return spec.request();
        }

        boolean created(String key) {
            return results.stream()
                    .anyMatch(r -> r.key().equals(key) && r.status() == ResultState.CREATED);
        }

        ModelingPlan view(boolean stale) {
            StartPlan r = request();
            return new ModelingPlan(
                    id,
                    r.dataSource(),
                    r.domain(),
                    r.revision(),
                    stale ? "" : review.signature(),
                    stale ? State.STALE : state,
                    r.probe(),
                    stale ? List.of() : r.goals(),
                    stale ? List.of() : r.references(),
                    stale ? List.of() : spec.tables(),
                    r.seconds(),
                    stale ? 0 : state == State.APPLYING ? selection.size() : spec.tables().size(),
                    stale
                            ? 0
                            : state == State.APPLYING || review.candidates().isEmpty()
                                    ? completed
                                    : spec.tables().size(),
                    created,
                    stale ? "来源、权限或口径已变化，请重新分析。" : message,
                    stale
                            ? List.of()
                            : review.candidates().stream()
                                    .map(ModelingPlan.PlanCandidate::of)
                                    .toList(),
                    results);
        }
    }

    String digest(Object value) {
        return Hashing.sha256(json.writeValueAsString(value));
    }

    <T> T transaction(Supplier<T> work) {
        return java.util.Objects.requireNonNull(tx.execute(status -> work.get()));
    }

    private Job map(ResultSet row, int i) throws SQLException {
        return new Job(
                row.getString("id"),
                row.getString("tenant"),
                row.getString("creator"),
                row.getString("access_ref"),
                row.getString("request_hash"),
                row.getString("attempt"),
                State.valueOf(row.getString("state")),
                row.getBoolean("cancel_requested"),
                row.getTimestamp("created_at").toInstant(),
                row.getTimestamp("deadline").toInstant(),
                row.getInt("completed"),
                row.getString("message"),
                json.readValue(row.getString("spec"), Spec.class),
                json.readValue(row.getString("review"), Review.class),
                List.of(json.readValue(row.getString("selection"), String[].class)),
                List.of(json.readValue(row.getString("results"), DraftResult[].class)));
    }

    Job find(Scope scope, String id, boolean lock) {
        return jdbc.sql(
                        "SELECT * FROM database_modeling_plan WHERE tenant=? AND creator=? AND id=?"
                                + " AND access_ref=?"
                                + (lock ? " FOR UPDATE" : ""))
                .params(scope.tenant(), scope.userId(), id, scope.permissionFingerprint())
                .query(this::map)
                .optional()
                .orElseThrow(ModelingPlan::missing);
    }

    List<Job> recent(Scope scope) {
        return jdbc.sql(
                        """
                        SELECT * FROM database_modeling_plan WHERE tenant=? AND creator=? AND access_ref=?
                        ORDER BY created_at DESC,id DESC LIMIT 10
                        """)
                .params(scope.tenant(), scope.userId(), scope.permissionFingerprint())
                .query(this::map)
                .list();
    }

    Optional<Job> existing(Scope scope, StartPlan start) {
        return jdbc.sql(
                        "SELECT * FROM database_modeling_plan WHERE tenant=? AND creator=? AND"
                                + " request_key=?")
                .params(scope.tenant(), scope.userId(), start.requestId())
                .query(this::map)
                .optional()
                .map(j -> {
                    if (!j.access().equals(scope.permissionFingerprint())) {
                        throw missing();
                    }
                    if (!j.digest().equals(digest(start))) {
                        throw conflict("请求标识已用于其他内容，请重新发起分析。");
                    }
                    return j;
                });
    }

    /** 在短事务中先串行检查名额，再提交任务。每个物理源最多一个任务，同租户最多两个。 */
    void admission() {
        jdbc.sql("SELECT singleton FROM modeling_admission WHERE singleton=1 FOR UPDATE")
                .query(Integer.class)
                .single();
        expire();
    }

    private void capacity(Scope scope, String source) {
        var active =
                jdbc.sql("SELECT tenant,source_key FROM database_modeling_plan WHERE " + ACTIVE)
                        .query((rs, i) -> List.of(rs.getString(1), rs.getString(2)))
                        .list();
        if (active.size() >= 8
                || active.stream().anyMatch(row -> row.getLast().equals(source))
                || active.stream().filter(row -> row.getFirst().equals(scope.tenant())).count()
                        >= 2) {
            throw new BiException(ErrorCode.RATE_LIMITED, "整库建模名额已满，请等待当前任务结束后重试。");
        }
    }

    Job insert(Scope scope, Spec spec) {
        var start = spec.request();
        capacity(scope, start.dataSource());
        var now = Instant.now();
        var id = UUID.randomUUID().toString();
        jdbc.sql(
                        """
                        INSERT INTO database_modeling_plan (id,tenant,creator,access_ref,request_key,request_hash,
                         source_key,attempt,state,lease_until,deadline,created_at,updated_at,spec,review,selection,results)
                        VALUES(?,?,?,?,?,?,?,?,'QUEUED',?,?,?,?,?,?,'[]','[]')
                        """)
                .params(
                        id,
                        scope.tenant(),
                        scope.userId(),
                        scope.permissionFingerprint(),
                        start.requestId(),
                        digest(start),
                        start.dataSource(),
                        UUID.randomUUID().toString(),
                        Timestamp.from(now.plusSeconds(LEASE_SECONDS)),
                        Timestamp.from(now.plusSeconds(start.seconds())),
                        Timestamp.from(now),
                        Timestamp.from(now),
                        json.writeValueAsString(spec),
                        json.writeValueAsString(new Review("", List.of())))
                .update();
        return find(scope, id, false);
    }

    Job restart(Scope scope, Job row, List<String> keys) {
        capacity(scope, row.request().dataSource());
        Instant now = Instant.now();
        int completed = keys.isEmpty() ? 0 : (int) keys.stream().filter(row::created).count();
        jdbc.sql(
                        """
                        UPDATE database_modeling_plan SET state=?,attempt=?,completed=?,cancel_requested=FALSE,
                          selection=?,lease_until=?,deadline=?,updated_at=?,message='' WHERE id=?
                        """)
                .params(
                        keys.isEmpty() ? "QUEUED" : "APPLYING",
                        UUID.randomUUID().toString(),
                        completed,
                        json.writeValueAsString(keys),
                        Timestamp.from(now.plusSeconds(LEASE_SECONDS)),
                        Timestamp.from(now.plusSeconds(row.request().seconds())),
                        Timestamp.from(now),
                        row.id())
                .update();
        return find(scope, row.id(), false);
    }

    void started(Job job) {
        live.put(job.id(), job.attempt());
        if (job.state() == State.QUEUED) {
            jdbc.sql(
                            "UPDATE database_modeling_plan SET state='RUNNING' WHERE id=? AND"
                                    + " attempt=? AND state='QUEUED'")
                    .params(job.id(), job.attempt())
                    .update();
        }
    }

    void release(Job job) {
        live.remove(job.id(), job.attempt());
    }

    void progress(Job job, int count) {
        jdbc.sql(
                        "UPDATE database_modeling_plan SET completed=? WHERE id=? AND attempt=? AND"
                                + " state='RUNNING'")
                .params(count, job.id(), job.attempt())
                .update();
    }

    void requestStop(Job job) {
        jdbc.sql(
                        "UPDATE database_modeling_plan SET cancel_requested=TRUE,message=? WHERE"
                                + " id=? AND attempt=? AND "
                                + ACTIVE)
                .params("正在取消，将保留已创建的草稿。", job.id(), job.attempt())
                .update();
    }

    void record(Job job, DraftResult result) {
        var results = new java.util.ArrayList<>(job.results());
        results.removeIf(r -> r.key().equals(result.key()));
        results.add(result);
        jdbc.sql(
                        "UPDATE database_modeling_plan SET results=?, completed=completed+1,"
                                + " updated_at=? WHERE id=? AND attempt=? AND state='APPLYING'")
                .params(
                        json.writeValueAsString(results),
                        Timestamp.from(Instant.now()),
                        job.id(),
                        job.attempt())
                .update();
    }

    void finish(Job job, State state, String message) {
        jdbc.sql(
                        "UPDATE database_modeling_plan SET"
                                + " state=?,message=?,lease_until=NULL,updated_at=? WHERE id=? AND"
                                + " attempt=? AND "
                                + ACTIVE)
                .params(
                        state.name(),
                        message,
                        Timestamp.from(Instant.now()),
                        job.id(),
                        job.attempt())
                .update();
    }

    void ready(Job job, List<Candidate> candidates) {
        var review =
                new Review(
                        digest(List.of(job.id(), job.access(), job.spec(), candidates)),
                        candidates);
        jdbc.sql(
                        "UPDATE database_modeling_plan SET review=?,completed=? WHERE id=? AND"
                                + " attempt=? AND state='RUNNING'")
                .params(
                        json.writeValueAsString(review),
                        job.spec().tables().size(),
                        job.id(),
                        job.attempt())
                .update();
        finish(job, State.READY, "分析完成，请核对每份草稿的粒度、时间、指标与关联。");
    }

    /** 取消仅请求停止。底层 JDBC 未返回时继续续租，不能把同源名额提前交给下一轮。 */
    @Scheduled(fixedDelayString = "PT15S", initialDelayString = "PT15S")
    void heartbeat() {
        live.forEach((id, attempt) ->
                jdbc.sql(
                                "UPDATE database_modeling_plan SET lease_until=? WHERE id=? AND"
                                        + " attempt=? AND "
                                        + ACTIVE)
                        .params(
                                Timestamp.from(Instant.now().plusSeconds(LEASE_SECONDS)),
                                id,
                                attempt)
                        .update());
        expire();
    }

    void expire() {
        var now = Timestamp.from(Instant.now());
        jdbc.sql(
                        "UPDATE database_modeling_plan SET"
                            + " state='INTERRUPTED',message=?,lease_until=NULL,updated_at=? WHERE"
                            + " lease_until<? AND "
                                + ACTIVE)
                .params("任务中断，请恢复后继续。已保存的草稿不会重复创建。", now, now)
                .update();
    }

    @Scheduled(fixedDelayString = "PT24H", initialDelayString = "PT1H")
    void purge() {
        jdbc.sql("DELETE FROM database_modeling_plan WHERE updated_at<? AND lease_until IS NULL")
                .param(Timestamp.from(Instant.now().minus(30, ChronoUnit.DAYS)))
                .update();
    }
}
