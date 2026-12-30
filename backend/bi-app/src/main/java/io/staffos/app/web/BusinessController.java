package io.staffos.app.web;

import io.staffos.app.intelligence.BusinessExplorer;
import io.staffos.app.intelligence.BusinessQuery.Selection;
import io.staffos.app.intelligence.QueryPilots;
import io.staffos.app.intelligence.QueryPilots.PilotSettings;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 问句只用于预览。执行只接受短期凭证，不接受 SQL、关联表达式或执行身份。 */
@RestController
@RequestMapping("/api/v1/ontology/explore")
public class BusinessController {
    private final BusinessExplorer explorer;
    private final QueryPilots settings;

    public BusinessController(BusinessExplorer explorer, QueryPilots settings) {
        this.explorer = explorer;
        this.settings = settings;
    }

    public record ObjectQuestionInput(String session, String text, List<String> datasets) {}

    @GetMapping("/pilots")
    public PilotSettings pilotSettings() {
        return settings.current(CurrentScope.get().tenant());
    }

    @PutMapping("/pilots")
    @Audited("business.pilots")
    public PilotSettings configurePilots(@RequestBody PilotSettings request) {
        return settings.update(CurrentScope.get(), request);
    }

    @PostMapping("/interpret")
    @Audited("business.interpret")
    public BusinessExplorer.Prepared interpretBusinessQuestion(
            @RequestBody ObjectQuestionInput request) {
        return explorer.interpret(
                CurrentScope.get(),
                request.session(),
                request.text(),
                request.datasets() == null ? List.of() : request.datasets());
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
