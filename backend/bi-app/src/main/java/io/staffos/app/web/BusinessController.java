package io.staffos.app.web;

import io.staffos.app.intelligence.BusinessExplorer;
import io.staffos.app.intelligence.BusinessQuery.Selection;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 只接受目录引用和已确认的选项，不接受查询文本、关联表达式或执行身份。 */
@RestController
@RequestMapping("/api/v1/ontology/explore")
public class BusinessController {
    private final BusinessExplorer explorer;

    public BusinessController(BusinessExplorer explorer) {
        this.explorer = explorer;
    }

    public record BrowseScope(List<String> datasets) {}

    @PostMapping("/catalog")
    public BusinessExplorer.Browse businessCatalog(@RequestBody BrowseScope request) {
        return explorer.catalog(
                CurrentScope.get(), request.datasets() == null ? List.of() : request.datasets());
    }

    @PostMapping("/values")
    @Audited("business.values")
    public List<BusinessExplorer.ValueOption> businessValues(@RequestBody Selection request) {
        return explorer.values(CurrentScope.get(), request);
    }

    @PostMapping("/prepare")
    @Audited("business.prepare")
    public BusinessExplorer.Prepared prepareBusinessQuery(@RequestBody Selection request) {
        return explorer.prepare(CurrentScope.get(), request);
    }

    @PostMapping("/execute")
    @Audited("business.query")
    public ResponseEntity<Void> executeBusinessQuery(
            @RequestBody BusinessExplorer.Execute request) {
        var scope = CurrentScope.get();
        explorer.answer(
                scope,
                request,
                r -> scope.hasRole(Access.SQL_EXPLORER) ? r : QueryController.masked(r));
        return ResponseEntity.noContent().build();
    }
}
