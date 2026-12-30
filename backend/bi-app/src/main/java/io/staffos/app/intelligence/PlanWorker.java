package io.staffos.app.intelligence;

import io.staffos.app.intelligence.ModelingPlan.DraftResult;
import io.staffos.app.intelligence.ModelingPlan.ResultState;
import io.staffos.app.intelligence.ModelingPlan.State;
import io.staffos.app.intelligence.PlanLedger.Job;
import io.staffos.app.store.JdbcAuditSink;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.governance.audit.AuditRecord;
import io.staffos.modeling.DatabasePlanner;
import io.staffos.modeling.DatabasePlanner.Candidate;
import java.time.Instant;
import java.util.HashSet;
import java.util.concurrent.Executor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/** 探测只读；用户确认后每份草稿与对应进度一起提交。 */
@Component
final class PlanWorker {
    private static final System.Logger LOG = System.getLogger(PlanWorker.class.getName());
    private final PlanLedger ledger;
    private final PlanCatalog catalog;
    private final ReleaseActor actors;
    private final DatabasePlanner planner;
    private final Executor executor;
    private final JdbcAuditSink audit;

    PlanWorker(
            PlanLedger ledger,
            PlanCatalog catalog,
            ReleaseActor actors,
            DatabasePlanner planner,
            @Qualifier("agentExecutor") Executor executor,
            JdbcAuditSink audit) {
        this.ledger = ledger;
        this.catalog = catalog;
        this.actors = actors;
        this.planner = planner;
        this.executor = executor;
        this.audit = audit;
    }

    void submit(Job job, Scope scope) {
        try {
            executor.execute(() -> run(job, scope));
        } catch (RuntimeException unavailable) {
            ledger.finish(job, State.FAILED, "任务派发失败，请恢复后重试。");
            throw ModelingPlan.conflict("任务派发失败，请在最近任务中恢复。");
        }
    }

    private void run(Job job, Scope scope) {
        try {
            ledger.started(job);
            check(job, ledger.find(scope, job.id(), false));
            var input = currentInput(job, scope);
            if (job.selection().isEmpty()) {
                analyze(job, scope, input);
            } else {
                create(job, scope, input);
            }
        } catch (Stopped e) {
            ledger.finish(job, e.state, e.getMessage());
        } catch (RuntimeException e) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "整库建模任务 {0} 中止，类型 {1}",
                    job.id(),
                    e.getClass().getSimpleName());
            ledger.finish(job, State.FAILED, "分析未完成，请核对来源和预算后恢复。已保存的草稿不受影响。");
        } finally {
            ledger.release(job);
        }
    }

    private void analyze(Job job, Scope scope, PlanCatalog.Input input) {
        var r = job.request();
        var tables = input.select(r);
        var candidates =
                planner.analyze(
                        scope,
                        r.dataSource(),
                        r.domain(),
                        tables,
                        r.probe(),
                        input.goals(r),
                        count -> {
                            var now = ledger.find(scope, job.id(), false);
                            check(job, now);
                            // 规则分析结束后的每次模型请求前后都重验权限，包括只读目录模式。
                            if (count == tables.size() && count == now.completed()) {
                                currentInput(job, scope);
                            }
                            if (count != now.completed()) {
                                ledger.progress(job, count);
                                if (r.probe()) {
                                    checkActor(job);
                                }
                            }
                        });
        if (candidates.size() != tables.size()
                || !new HashSet<>(job.spec().tables())
                        .equals(
                                new HashSet<>(
                                        candidates.stream().map(Candidate::table).toList()))) {
            throw new Stopped(State.FAILED, "目录分析未覆盖所有已选表，请缩小范围后重试。");
        }
        ledger.transaction(() -> {
            currentInput(job, scope);
            check(job, ledger.find(scope, job.id(), true));
            ledger.ready(job, candidates);
            return true;
        });
    }

    private void create(Job job, Scope scope, PlanCatalog.Input input) {
        var r = job.request();
        var tables = input.select(r);
        var requested = new HashSet<>(job.selection());
        var batch =
                planner.batch(
                        scope,
                        r.dataSource(),
                        r.domain(),
                        tables,
                        r.probe(),
                        input.goals(r),
                        () -> check(job, ledger.find(scope, job.id(), false)));
        for (var item : job.review().candidates()) {
            if (!requested.contains(item.key()) || job.created(item.key())) {
                continue;
            }
            check(job, ledger.find(scope, job.id(), false));
            checkActor(job);
            boolean saved;
            try {
                saved =
                        ledger.transaction(() -> {
                            var draft = batch.create(item, () -> beforeSave(job, scope));
                            if (!item.key().equals(draft.key())) {
                                throw ModelingPlan.conflict("草稿与确认内容不一致。");
                            }
                            record(
                                    job,
                                    scope,
                                    new DraftResult(
                                            item.key(), ResultState.CREATED, "已创建草稿，尚未发布。"));
                            return true;
                        });
            } catch (Stopped stop) {
                throw stop;
            } catch (RuntimeException failure) {
                currentInput(job, scope);
                var reason =
                        failure instanceof BiException
                                ? "候选依据变化或标识已占用，请核对后重试。"
                                : "保存失败，未提交该草稿。可重试。";
                ledger.transaction(() -> {
                    record(job, scope, new DraftResult(item.key(), ResultState.FAILED, reason));
                    return true;
                });
                saved = false;
            }
            logResult(job, item.key(), saved);
        }
        ledger.transaction(() -> {
            var row = ledger.find(scope, job.id(), true);
            check(job, row);
            boolean all =
                    row.review().candidates().stream()
                            .filter(c -> "READY".equals(c.status()))
                            .allMatch(c -> row.created(c.key()));
            ledger.finish(
                    job,
                    all ? State.COMPLETED : State.PARTIAL,
                    all ? "全部可采用项已生成草稿，发布前请逐份检查。" : "已处理本次选择。可继续选择其他候选或重试失败项。");
            return true;
        });
    }

    private void logResult(Job job, String key, boolean saved) {
        try {
            audit.record(
                    new AuditRecord(
                            Instant.now(),
                            job.tenant(),
                            job.creator(),
                            "modeling.draft",
                            key,
                            saved ? "ok" : "failed",
                            0));
        } catch (RuntimeException failed) {
            LOG.log(System.Logger.Level.WARNING, "建模任务 {0} 写入审计失败", job.id());
        }
    }

    private void beforeSave(Job job, Scope scope) {
        currentInput(job, scope);
        check(job, ledger.find(scope, job.id(), true));
    }

    private void record(Job job, Scope scope, DraftResult result) {
        var row = ledger.find(scope, job.id(), true);
        check(job, row);
        ledger.record(row, result);
    }

    private void checkActor(Job job) {
        try {
            var current = actors.current(job.tenant(), job.creator());
            PlanCatalog.requireAccess(current);
            if (!job.access().equals(current.permissionFingerprint())) {
                throw ModelingPlan.missing();
            }
        } catch (BiException lost) {
            throw new Stopped(State.STALE, "权限发生变化，任务已停止。");
        }
    }

    private PlanCatalog.Input currentInput(Job job, Scope scope) {
        checkActor(job);
        try {
            var input = catalog.load(scope, job.request().dataSource());
            input.select(job.request());
            return input;
        } catch (BiException missing) {
            throw new Stopped(State.STALE, "目录、口径或来源已变化，请重新分析。");
        }
    }

    private static void check(Job original, Job current) {
        if (!original.attempt().equals(current.attempt()) || !current.state().busy()) {
            throw new Stopped(State.INTERRUPTED, "任务已由其他运行接管。");
        }
        if (current.cancelled()) {
            throw new Stopped(State.CANCELLED, "任务已取消，已保存的草稿会保留。");
        }
        if (!current.deadline().isAfter(Instant.now())) {
            throw new Stopped(State.TIMED_OUT, "超过时间预算，未完成的部分不作为建模依据，请恢复或缩小范围。");
        }
    }

    private static final class Stopped extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final State state;

        Stopped(State state, String reason) {
            super(reason);
            this.state = state;
        }
    }
}
