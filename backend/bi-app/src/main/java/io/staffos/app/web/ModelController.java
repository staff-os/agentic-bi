package io.staffos.app.web;

import io.staffos.app.config.ModelCatalog;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 仅提供可用模型的名称和标识给问数用户。 */
@RestController
@RequestMapping("/api/v1/models")
public class ModelController {
    private final ModelCatalog catalog;

    public ModelController(ModelCatalog catalog) {
        this.catalog = catalog;
    }

    @GetMapping("/options")
    public ModelCatalog.ModelOptions options() {
        return catalog.options(CurrentScope.get());
    }

    @GetMapping
    public ModelCatalog.ModelOverview list() {
        return catalog.overview(CurrentScope.get());
    }

    @PostMapping("/test")
    @Audited("model.test")
    public Map<String, Long> test(
            @RequestParam(defaultValue = "") String id,
            @RequestBody ModelCatalog.ModelDraft draft) {
        return Map.of("elapsedMs", catalog.test(CurrentScope.get(), id, draft));
    }

    @PostMapping
    @Audited("model.create")
    public ModelCatalog.ModelOverview create(
            @RequestParam long revision, @RequestBody ModelCatalog.ModelDraft draft) {
        catalog.upsert(CurrentScope.get(), "", revision, draft);
        return list();
    }

    @PutMapping("/{id}")
    @Audited("model.update")
    public ModelCatalog.ModelOverview update(
            @PathVariable String id,
            @RequestParam long revision,
            @RequestBody ModelCatalog.ModelDraft draft) {
        catalog.upsert(CurrentScope.get(), id, revision, draft);
        return list();
    }

    @PutMapping("/routing")
    @Audited("model.routing")
    public ModelCatalog.ModelOverview route(
            @RequestParam long revision, @RequestBody ModelCatalog.ModelRouting routing) {
        catalog.route(CurrentScope.get(), revision, routing);
        return list();
    }

    @DeleteMapping("/{id}")
    @Audited("model.delete")
    public ModelCatalog.ModelOverview remove(@PathVariable String id, @RequestParam long revision) {
        catalog.delete(CurrentScope.get(), id, revision);
        return list();
    }
}
