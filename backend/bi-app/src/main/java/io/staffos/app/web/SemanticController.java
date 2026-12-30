package io.staffos.app.web;

import io.staffos.app.intelligence.SemanticWorkbenchService;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.modeling.yaml.SemanticYamlCodec;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.CaliberGovernance;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The semantic catalog as the user sees it: only visible domains. */
@RestController
@RequestMapping("/api/v1/semantic")
public class SemanticController {
    private final SemanticRepository semantics;
    private final CaliberGovernance governance;
    private final SemanticWorkbenchService workbench;
    private final SemanticSearch search = new SemanticSearch();

    public SemanticController(
            SemanticRepository semantics,
            CaliberGovernance governance,
            SemanticWorkbenchService workbench) {
        this.semantics = semantics;
        this.governance = governance;
        this.workbench = workbench;
    }

    /**
     * Catalog entry for a metric.
     *
     * @param key key
     * @param name name
     * @param synonyms synonyms
     * @param description description
     * @param domain domain
     * @param unit unit
     * @param format format
     * @param defaultCaliber default caliber id
     */
    public record MetricInfo(
            String key,
            String name,
            List<String> synonyms,
            String description,
            String domain,
            String unit,
            String format,
            String defaultCaliber) {}

    /**
     * Catalog entry for a dimension.
     *
     * @param key key
     * @param name name
     * @param synonyms synonyms
     * @param values canonical values
     * @param parent the coarser dimension this one rolls up to, which can be drilled into this one
     */
    public record DimensionInfo(
            String key,
            String name,
            List<String> synonyms,
            List<String> values,
            @Nullable String parent) {}

    /**
     * The catalog.
     *
     * @param version model version
     * @param metrics visible metrics
     * @param dimensions visible dimensions
     * @param verifiedQuestions questions with verified answers
     */
    public record Catalog(
            long version,
            List<MetricInfo> metrics,
            List<DimensionInfo> dimensions,
            List<String> verifiedQuestions) {}

    @GetMapping("/catalog")
    public Catalog catalog() {
        Scope scope = CurrentScope.get();
        SemanticModel m = semantics.current(scope);
        List<MetricInfo> metrics =
                m.metrics().stream()
                        .filter(x -> SemanticSearch.queryable(m, x, scope))
                        .map(x ->
                                new MetricInfo(
                                        x.key(),
                                        x.name(),
                                        x.synonyms(),
                                        x.description(),
                                        x.domain(),
                                        String.valueOf(x.unit()),
                                        String.valueOf(x.format()),
                                        String.valueOf(x.defaultCaliber())))
                        .toList();
        List<DimensionInfo> dims =
                m.dimensions().stream()
                        .filter(x -> SemanticSearch.visible(m, x.domain(), scope))
                        .map(x ->
                                new DimensionInfo(
                                        x.key(),
                                        x.name(),
                                        x.synonyms(),
                                        x.values().stream()
                                                .map(Dimension.DimensionValue::value)
                                                .toList(),
                                        x.parent()))
                        .toList();
        List<String> questions =
                m.verifiedQueries(scope.tenant()).stream()
                        .filter(q -> !q.disabled())
                        .filter(q ->
                                q.metrics().stream()
                                        .allMatch(k ->
                                                m.metric(k)
                                                        .map(x ->
                                                                SemanticSearch.queryable(
                                                                        m, x, scope))
                                                        .orElse(false)))
                        .map(q -> q.question())
                        .toList();
        return new Catalog(m.version(), metrics, dims, questions);
    }

    @GetMapping("/search")
    public List<SemanticSearch.Hit> search(@RequestParam String q) {
        return search.search(semantics.current(CurrentScope.get()), q, CurrentScope.get());
    }

    @GetMapping("/metrics/{key}")
    public Map<String, Object> metric(@PathVariable String key) {
        Scope scope = CurrentScope.get();
        SemanticModel m = semantics.current(scope);
        Metric metric =
                m.metric(key)
                        .filter(x -> SemanticSearch.queryable(m, x, scope))
                        .orElseThrow(
                                () -> new BiException(ErrorCode.NOT_FOUND, "No metric " + key));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("metric", metric);
        out.put(
                "calibers",
                m.calibersOf(key).stream()
                        .sorted((a, b) -> Integer.compare(a.version(), b.version()))
                        .map(SemanticController::caliber)
                        .toList());
        return out;
    }

    @GetMapping("/workbench")
    public SemanticWorkbenchService.WorkbenchView workbench() {
        return workbench.workbench(CurrentScope.get());
    }

    @PostMapping("/ai-draft")
    public SemanticWorkbenchService.AiDraftResponse aiDraft(
            @RequestBody SemanticWorkbenchService.AiDraftRequest request) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return workbench.aiDraft(scope, request);
    }

    public record YamlRequest(String yaml) {}

    @GetMapping("/yaml/export")
    public SemanticWorkbenchService.YamlExportResponse exportYaml(
            @RequestParam(required = false) @Nullable String domain,
            @RequestParam(required = false) @Nullable String dataset) {
        return workbench.exportYaml(CurrentScope.get(), domain, dataset);
    }

    @PostMapping("/yaml/validate")
    public SemanticYamlCodec.ValidationResult validateYaml(@RequestBody YamlRequest request) {
        return workbench.validateYaml(CurrentScope.get(), request.yaml());
    }

    @PostMapping("/yaml/import")
    @Audited("semantic.yaml.import")
    public SemanticWorkbenchService.YamlImportResponse importYaml(
            @RequestBody YamlRequest request) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return workbench.importYaml(scope, request.yaml());
    }

    @GetMapping("/metrics/{key}/impact")
    public CaliberGovernance.Impact impact(@PathVariable String key) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return governance.impact(key, scope.tenant());
    }

    private static Map<String, Object> caliber(MetricCaliber c) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", c.id());
        out.put("version", c.version());
        out.put("status", c.status());
        out.put("filters", c.filters());
        out.put("additivity", c.additivity());
        out.put("scenario", c.scenario());
        return out;
    }
}
