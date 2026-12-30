package io.staffos.app.web;

import io.staffos.app.store.LogicalViewService;
import io.staffos.app.store.LogicalViewService.LogicalViewRequest;
import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.semantic.model.LogicalView;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 独立可复用逻辑视图管理接口。 */
@RestController
@RequestMapping("/api/v1/logical-views")
public class LogicalViewController {
    private final LogicalViewService views;

    public LogicalViewController(LogicalViewService views) {
        this.views = views;
    }

    @GetMapping
    public List<LogicalView> list() {
        return views.list(CurrentScope.get());
    }

    @GetMapping("/{key}")
    public LogicalView get(@PathVariable String key) {
        return views.get(CurrentScope.get(), key);
    }

    @PostMapping
    @Audited("logical_view.create")
    public ResponseEntity<LogicalView> create(@RequestBody LogicalViewRequest request) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return ResponseEntity.status(HttpStatus.CREATED).body(views.create(scope, request));
    }

    @PutMapping("/{key}")
    @Audited("logical_view.update")
    public LogicalView update(@PathVariable String key, @RequestBody LogicalViewRequest request) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return views.update(scope, key, request);
    }

    @DeleteMapping("/{key}")
    @Audited("logical_view.delete")
    public ResponseEntity<Void> delete(@PathVariable String key) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        views.delete(scope, key);
        return ResponseEntity.noContent().build();
    }
}
