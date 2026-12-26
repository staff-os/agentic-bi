package io.staffos.app.web;

import io.staffos.app.intelligence.ReconciliationBook;
import io.staffos.app.intelligence.ReconciliationTasks;
import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.reconcile.Reconciliation;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ReconciliationController {
    private final ReconciliationBook book;
    private final ReconciliationTasks tasks;

    public ReconciliationController(ReconciliationBook book, ReconciliationTasks tasks) {
        this.book = book;
        this.tasks = tasks;
    }

    public record ReconciliationWorkspace(
            ReconciliationBook.ReconcileWorkspace definitions,
            List<ReconciliationTasks.ReconcileRunView> runs) {}

    @GetMapping("/reconciliations")
    public ReconciliationWorkspace reconciliationWorkspace() {
        Scope scope = CurrentScope.get();
        return new ReconciliationWorkspace(book.workspace(scope), tasks.mine(scope));
    }

    @PostMapping("/reconciliations")
    @Audited("reconciliation.create")
    public ReconciliationBook.ReconcileSpec createReconciliation(
            @RequestBody Reconciliation.ReconcileDefinition request) {
        return book.create(CurrentScope.get(), request);
    }

    @PostMapping("/reconciliations/{id}/revisions")
    @Audited("reconciliation.revise")
    public ReconciliationBook.ReconcileSpec reviseReconciliation(
            @PathVariable String id, @RequestBody ReconciliationBook.ReconcileRevision request) {
        return book.revise(CurrentScope.get(), id, request);
    }

    @PostMapping("/reconciliations/{id}/freeze")
    @Audited("reconciliation.freeze")
    public ReconciliationBook.ReconcileSpec freezeReconciliation(
            @PathVariable String id, @RequestBody ReconciliationBook.ReconcileFreeze request) {
        return book.freeze(CurrentScope.get(), id, request);
    }

    @PostMapping("/reconciliations/{id}/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Audited("reconciliation.run")
    public ReconciliationTasks.ReconcileRunView startReconciliation(
            @PathVariable String id,
            @RequestBody ReconciliationTasks.ReconcileStart start,
            @RequestHeader("Idempotency-Key") String key) {
        return tasks.start(CurrentScope.get(), id, start, key);
    }

    @GetMapping("/reconciliation-runs/{id}")
    @Audited("reconciliation.read")
    public ReconciliationTasks.ReconcileRunView readReconciliation(@PathVariable String id) {
        return tasks.view(CurrentScope.get(), id);
    }

    @PostMapping("/reconciliation-runs/{id}/cancel")
    @Audited("reconciliation.cancel")
    public ReconciliationTasks.ReconcileRunView cancelReconciliation(
            @PathVariable String id, @RequestBody ReconciliationTasks.ReconcileCancel cancel) {
        return tasks.cancel(CurrentScope.get(), id, cancel);
    }
}
