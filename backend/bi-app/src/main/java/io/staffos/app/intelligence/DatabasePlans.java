package io.staffos.app.intelligence;

import static io.staffos.app.intelligence.ModelingPlan.conflict;
import static io.staffos.app.intelligence.ModelingPlan.invalid;

import io.staffos.app.intelligence.ModelingPlan.ApplyPlan;
import io.staffos.app.intelligence.ModelingPlan.ModelingCatalog;
import io.staffos.app.intelligence.ModelingPlan.StartPlan;
import io.staffos.app.intelligence.ModelingPlan.State;
import io.staffos.app.intelligence.PlanLedger.Job;
import io.staffos.app.intelligence.PlanLedger.Spec;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatabasePlanner.Candidate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.springframework.stereotype.Service;

/** 任务仅由原操作者在相同权限下重读或推进。选择只传标识，不接收客户端构造的草稿。 */
@Service
public class DatabasePlans {
    private final PlanCatalog catalog;
    private final PlanLedger ledger;
    private final PlanWorker worker;

    private record Dispatch(Job job, boolean submit) {}

    public DatabasePlans(PlanCatalog catalog, PlanLedger ledger, PlanWorker worker) {
        this.catalog = catalog;
        this.ledger = ledger;
        this.worker = worker;
    }

    public ModelingCatalog catalog(Scope scope, String source) {
        PlanCatalog.requireAccess(scope);
        return catalog.load(scope, source).catalog();
    }

    public ModelingPlan start(Scope scope, StartPlan start) {
        PlanCatalog.requireAccess(scope);
        var input = catalog.load(scope, start.dataSource());
        var tables = input.select(start).stream().map(TableMeta::qualifiedName).toList();
        var dispatch =
                ledger.transaction(() -> {
                    ledger.admission();
                    return ledger.existing(scope, start)
                            .map(j -> new Dispatch(j, false))
                            .orElseGet(() ->
                                    new Dispatch(
                                            ledger.insert(scope, new Spec(start, tables)), true));
                });
        return dispatch(dispatch, scope);
    }

    private ModelingPlan dispatch(Dispatch task, Scope scope) {
        if (task.submit()) {
            worker.submit(task.job(), scope);
        }
        return task.job().view(false);
    }

    public List<ModelingPlan> recent(Scope scope) {
        PlanCatalog.requireAccess(scope);
        var catalogs = new HashMap<String, ModelingCatalog>();
        var result = new ArrayList<ModelingPlan>();
        for (var job : ledger.recent(scope)) {
            try {
                var snapshot =
                        catalogs.computeIfAbsent(
                                job.request().dataSource(), key -> catalog(scope, key));
                result.add(view(job, snapshot));
            } catch (BiException hidden) {
                // 来源已删除或权限已撤销，不在列表暴露历史目录。
            }
        }
        return List.copyOf(result);
    }

    public ModelingPlan get(Scope scope, String id) {
        PlanCatalog.requireAccess(scope);
        var job = ledger.find(scope, id, false);
        return view(job, catalog(scope, job.request().dataSource()));
    }

    private static ModelingPlan view(Job job, ModelingCatalog catalog) {
        if (catalog.domains().stream().noneMatch(d -> d.key().equals(job.request().domain()))) {
            throw ModelingPlan.missing();
        }
        return job.view(
                !catalog.revision().equals(job.request().revision()) || job.state() == State.STALE);
    }

    public ModelingPlan cancel(Scope scope, String id) {
        PlanCatalog.requireAccess(scope);
        var job = ledger.find(scope, id, false);
        ledger.requestStop(job);
        return get(scope, id);
    }

    public ModelingPlan resume(Scope scope, String id) {
        validate(scope, id);
        var dispatch =
                ledger.transaction(() -> {
                    ledger.admission();
                    var job = ledger.find(scope, id, true);
                    if (job.state().busy()) {
                        return new Dispatch(job, false);
                    }
                    if (!job.state().resumable()) {
                        throw conflict("当前任务无需恢复或目录已过期。");
                    }
                    return new Dispatch(ledger.restart(scope, job, job.selection()), true);
                });
        return dispatch(dispatch, scope);
    }

    public ModelingPlan apply(Scope scope, String id, ApplyPlan selection) {
        validate(scope, id);
        var dispatch =
                ledger.transaction(() -> {
                    ledger.admission();
                    var job = ledger.find(scope, id, true);
                    checkSelection(job, selection);
                    var keys = selection.keys();
                    if (keys.stream().allMatch(job::created)
                            || job.state() == State.APPLYING && job.selection().equals(keys)) {
                        return new Dispatch(job, false);
                    }
                    if (job.state() != State.READY && job.state() != State.PARTIAL) {
                        throw conflict("任务尚未完成或已中止，请先查看任务状态。");
                    }
                    return new Dispatch(ledger.restart(scope, job, keys), true);
                });
        return dispatch(dispatch, scope);
    }

    private void validate(Scope scope, String id) {
        PlanCatalog.requireAccess(scope);
        var job = ledger.find(scope, id, false);
        catalog.load(scope, job.request().dataSource()).select(job.request());
    }

    private static void checkSelection(Job job, ApplyPlan selection) {
        if (!job.review().signature().equals(selection.signature())) {
            throw conflict("请使用本次分析返回的完整方案重新确认。");
        }
        var allowed =
                job.review().candidates().stream()
                        .filter(c -> "READY".equals(c.status()))
                        .map(Candidate::key)
                        .toList();
        if (!allowed.containsAll(selection.keys())) {
            throw invalid("只能选择本方案中可采用的候选。");
        }
    }
}
