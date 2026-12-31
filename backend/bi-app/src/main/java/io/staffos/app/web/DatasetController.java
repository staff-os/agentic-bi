package io.staffos.app.web;

import io.staffos.app.intelligence.OntologyEnrichmentService;
import io.staffos.app.store.JdbcAuditSink;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.dashboard.DashboardService;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.FieldValueProfile;
import io.staffos.datasource.JoinCheck;
import io.staffos.datasource.TablePreview;
import io.staffos.governance.audit.AuditRecord;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.modeling.AutoModeler;
import io.staffos.modeling.CalcFieldService;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.Issue;
import io.staffos.modeling.ModelingService;
import io.staffos.modeling.ModelingService.CollectedValues;
import io.staffos.modeling.ModelingService.CreateRequest;
import io.staffos.modeling.ModelingService.JoinSuggestion;
import io.staffos.modeling.ModelingService.Summary;
import io.staffos.modeling.ModelingService.View;
import io.staffos.modeling.RelationAudit;
import io.staffos.modeling.SqlDatasets.SqlCheckResult;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Dataset modeling for data stewards and admins. */
@RestController
@RequestMapping("/api/v1/datasets")
public class DatasetController {
    private final ModelingService service;
    private final DataSourceService dataSources;
    private final SemanticRepository semantics;
    private final JdbcAuditSink audit;
    private final DashboardService dashboards;
    private final OntologyEnrichmentService enrichment;
    private final Clock clock;

    public DatasetController(
            ModelingService service,
            DataSourceService dataSources,
            SemanticRepository semantics,
            JdbcAuditSink audit,
            DashboardService dashboards,
            OntologyEnrichmentService enrichment,
            Clock clock) {
        this.service = service;
        this.dataSources = dataSources;
        this.semantics = semantics;
        this.audit = audit;
        this.dashboards = dashboards;
        this.enrichment = enrichment;
        this.clock = clock;
    }

    /**
     * Choices for the create form and the editor.
     *
     * @param domains business domains
     * @param dataSources sources that can be modeled and passed their last test
     * @param dimensions dimensions that exist, for reuse
     * @param metrics keys of metrics that exist
     */
    public record Options(
            List<Named> domains,
            List<SourceOption> dataSources,
            List<DimensionOption> dimensions,
            List<String> metrics) {}

    /**
     * A key and a name.
     *
     * @param key key
     * @param name name
     */
    public record Named(String key, String name) {}

    /**
     * A data source to build on.
     *
     * @param key key
     * @param name name
     * @param type type label
     * @param builtIn configured by the deployment
     */
    public record SourceOption(String key, String name, String type, boolean builtIn) {}

    /**
     * An existing dimension.
     *
     * @param key key
     * @param name name
     * @param synonyms synonyms
     * @param rowPolicyAttribute the user attribute that filters it, when a row policy applies
     */
    public record DimensionOption(
            String key, String name, List<String> synonyms, @Nullable String rowPolicyAttribute) {}

    /**
     * A join check with the match rate spelled out.
     *
     * @param completed both probes finished
     * @param lookupUnique lookup keys are unique
     * @param duplicates sample duplicated keys
     * @param sampledRows base rows sampled
     * @param matchedRows sampled rows that matched
     * @param matchRate matched share, 0..1
     * @param error why the check did not finish
     */
    public record JoinCheckView(
            boolean completed,
            boolean lookupUnique,
            List<String> duplicates,
            long sampledRows,
            long matchedRows,
            double matchRate,
            @Nullable String error) {
        static JoinCheckView of(JoinCheck c) {
            return new JoinCheckView(
                    c.completed(),
                    c.lookupUnique(),
                    c.duplicates(),
                    c.sampledRows(),
                    c.matchedRows(),
                    c.matchRate(),
                    c.error());
        }
    }

    /**
     * The publish dialog's content.
     *
     * @param publishable no blocking issue
     * @param issues errors and warnings
     * @param joinChecks per join alias
     * @param changes differences from the published version
     * @param questions questions to try
     * @param relationAudits 管理员授权的全量关联核验，普通检查为空
     */
    public record ValidationView(
            boolean publishable,
            List<Issue> issues,
            Map<String, JoinCheckView> joinChecks,
            List<String> changes,
            List<String> questions,
            List<RelationAudit> relationAudits) {
        static ValidationView of(ModelingService.Validation v) {
            Map<String, JoinCheckView> checks = new LinkedHashMap<>();
            v.joinChecks().forEach((k, c) -> checks.put(k, JoinCheckView.of(c)));
            return new ValidationView(
                    v.publishable(),
                    v.issues(),
                    checks,
                    v.changes(),
                    v.questions(),
                    v.relationAudits());
        }
    }

    /**
     * After publishing.
     *
     * @param dataset the dataset as the editor shows it
     * @param modelVersion semantic layer version
     * @param validation the checks that passed
     */
    public record PublishView(View dataset, long modelVersion, ValidationView validation) {}

    /**
     * A join to check against the unsaved draft.
     *
     * @param draft the draft
     * @param join the join
     */
    public record JoinCheckRequest(DatasetSpec draft, JoinSpec join) {}

    /**
     * A calculated or group field to check against a draft.
     *
     * @param draft the draft as edited
     * @param field the field, added to the draft or replacing the one with its key
     */
    public record CalcRequest(DatasetSpec draft, FieldSpec field) {}

    /**
     * A custom SQL query to validate and sample against a data source.
     *
     * @param dataSource data source key
     * @param sql read-only SELECT query
     */
    public record SqlCheckRequest(String dataSource, String sql) {}

    @GetMapping
    public List<Summary> listDatasets() {
        Scope scope = steward();
        return service.list(scope.tenant());
    }

    @GetMapping("/options")
    public Options datasetOptions() {
        Scope scope = steward();
        SemanticModel m = semantics.current(scope);
        Map<String, String> policies = new LinkedHashMap<>();
        m.rowPolicies().forEach(p -> policies.put(p.dimension(), p.attribute()));
        return new Options(
                m.domains().stream().map(d -> new Named(d.key(), d.name())).toList(),
                dataSources.list(scope.tenant()).stream()
                        .filter(r -> r.status() == DataSourceRecord.Status.OK)
                        .map(r ->
                                new SourceOption(r.key(), r.name(), r.type().label(), r.builtIn()))
                        .toList(),
                m.dimensions().stream()
                        .map(d ->
                                new DimensionOption(
                                        d.key(), d.name(), d.synonyms(), policies.get(d.key())))
                        .toList(),
                m.metrics().stream().map(x -> x.key()).toList());
    }

    @PostMapping("/sql/check")
    @Audited("dataset.check-sql")
    public SqlCheckResult checkSql(@RequestBody SqlCheckRequest request) {
        Scope scope = steward();
        return service.checkSql(scope.tenant(), request.dataSource(), request.sql());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public View createDataset(@RequestBody CreateRequest request) {
        Scope scope = steward();
        long start = System.nanoTime();
        String target = request.key() == null ? "" : request.key();
        String outcome = "ok";
        try {
            service.create(scope.tenant(), scope.userId(), request);
            return service.get(scope.tenant(), request.key());
        } catch (BiException e) {
            outcome = e.code().name();
            throw e;
        } finally {
            audit.record(
                    new AuditRecord(
                            clock.instant(),
                            scope.tenant(),
                            scope.userId(),
                            "dataset.create",
                            target,
                            outcome,
                            (System.nanoTime() - start) / 1_000_000));
        }
    }

    @GetMapping("/{key}")
    public View getDataset(@PathVariable String key) {
        Scope scope = steward();
        return service.get(scope.tenant(), key);
    }

    @PutMapping("/{key}")
    @Audited("dataset.save")
    public View saveDataset(
            @PathVariable String key, @RequestParam long version, @RequestBody DatasetSpec draft) {
        Scope scope = steward();
        service.save(scope.tenant(), scope.userId(), key, draft, version);
        return service.get(scope.tenant(), key);
    }

    @DeleteMapping("/{key}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Audited("dataset.delete")
    public void deleteDataset(@PathVariable String key) {
        Scope scope = steward();
        // Dashboards keep queries, not data: removing metrics they use would break them silently.
        List<String> users =
                semantics.current(scope).calibers().stream()
                        .filter(c -> c.dataset().equals(key))
                        .map(c -> c.metric())
                        .distinct()
                        .flatMap(m -> dashboards.assetsUsing(m, scope.tenant()).stream())
                        .distinct()
                        .toList();
        if (!users.isEmpty()) {
            throw new BiException(
                    ErrorCode.CONFLICT,
                    "数据集的指标正在被看板使用，不能删除：" + String.join("、", users),
                    Map.of("assets", users));
        }
        service.delete(scope.tenant(), key);
    }

    @PostMapping("/{key}/model-suggestions")
    @Audited("dataset.discover")
    public AutoModeler.Advice discoverModel(
            @PathVariable String key, @RequestParam long version, @RequestBody DatasetSpec draft) {
        var scope = steward();
        return service.automatic(scope, key, draft, version).preview(scope, version);
    }

    @PostMapping("/{key}/model-suggestions/apply")
    @Audited("dataset.adopt")
    public DatasetSpec adoptModel(
            @PathVariable String key, @RequestBody AutoModeler.Adoption request) {
        var scope = steward();
        if (request.draft() == null || request.choices() == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "缺少草稿或所选建议");
        }
        return service.automatic(scope, key, request.draft(), request.version())
                .apply(scope, request);
    }

    @PostMapping("/{key}/rule-suggestions")
    @Audited("dataset.extract-rules")
    public OntologyEnrichmentService.RuleSuggestionResponse extractRules(
            @PathVariable String key,
            @RequestBody(required = false)
                    OntologyEnrichmentService.@Nullable RuleSuggestionRequest req) {
        return enrichment.suggestRules(steward(), key, req);
    }

    @PostMapping("/{key}/rule-suggestions/adopt")
    @Audited("dataset.adopt-rules")
    public OntologyEnrichmentService.AdoptRulesResponse adoptRules(
            @PathVariable String key,
            @RequestBody OntologyEnrichmentService.AdoptRulesRequest request) {
        return enrichment.adoptRules(steward(), key, request);
    }

    @GetMapping("/{key}/rule-drift")
    public OntologyEnrichmentService.RuleDriftReport ruleDrift(@PathVariable String key) {
        return enrichment.checkRuleDrift(steward(), key, null);
    }

    @PostMapping("/{key}/rule-drift")
    public OntologyEnrichmentService.RuleDriftReport checkRuleDrift(
            @PathVariable String key,
            @RequestBody(required = false)
                    OntologyEnrichmentService.@Nullable RuleSuggestionRequest req) {
        return enrichment.checkRuleDrift(steward(), key, req == null ? null : req.sql());
    }

    @PostMapping("/{key}/value-profiles/refresh")
    @Audited("dataset.profile-values")
    public List<FieldValueProfile> refreshValueProfiles(@PathVariable String key) {
        return enrichment.refreshValueProfiles(steward(), key);
    }

    @GetMapping("/{key}/value-profiles")
    public List<FieldValueProfile> listValueProfiles(@PathVariable String key) {
        return enrichment.listValueProfiles(steward(), key);
    }

    @PostMapping("/{key}/joins/suggest")
    public JoinSuggestion suggestJoin(
            @PathVariable String key, @RequestParam String table, @RequestBody DatasetSpec draft) {
        Scope scope = steward();
        return service.suggestJoin(scope.tenant(), key, draft, table);
    }

    @PostMapping("/{key}/joins/check")
    @Audited("dataset.check-join")
    public JoinCheckView checkJoin(
            @PathVariable String key, @RequestBody JoinCheckRequest request) {
        Scope scope = steward();
        return JoinCheckView.of(
                service.checkJoin(scope.tenant(), key, request.draft(), request.join()));
    }

    @PostMapping("/{key}/fields/{field}/values")
    @Audited("dataset.collect-values")
    public CollectedValues collectValues(
            @PathVariable String key, @PathVariable String field, @RequestBody DatasetSpec draft) {
        Scope scope = steward();
        return service.collectValues(scope.tenant(), key, draft, field, scope);
    }

    @PostMapping("/{key}/calc/check")
    @Audited("dataset.check-calc")
    public CalcFieldService.CalcCheck checkCalc(
            @PathVariable String key, @RequestBody CalcRequest request) {
        Scope scope = steward();
        return service.calculated()
                .check(scope.tenant(), key, request.draft(), request.field(), scope);
    }

    @PostMapping("/{key}/calc/groups")
    @Audited("dataset.preview-groups")
    public List<CalcFieldService.GroupCount> previewGroups(
            @PathVariable String key, @RequestBody CalcRequest request) {
        Scope scope = steward();
        return service.calculated()
                .groups(scope.tenant(), key, request.draft(), request.field(), scope);
    }

    @PostMapping("/{key}/preview")
    @Audited("dataset.preview")
    public TablePreview previewDataset(@PathVariable String key, @RequestBody DatasetSpec draft) {
        Scope scope = steward();
        return service.preview(scope.tenant(), key, draft, scope);
    }

    @PostMapping("/{key}/metrics/{metric}/trial")
    @Audited("dataset.trial")
    public QueryResult trialMetric(
            @PathVariable String key, @PathVariable String metric, @RequestBody DatasetSpec draft) {
        Scope scope = steward();
        return service.trial(scope.tenant(), key, draft, metric, scope);
    }

    @PostMapping("/{key}/validate")
    public ValidationView validateDataset(
            @PathVariable String key,
            @RequestBody(required = false) @Nullable DatasetSpec draft,
            @RequestParam(defaultValue = "false") boolean full,
            @RequestParam(required = false) @Nullable Long version) {
        Scope scope = steward();
        if (full) {
            if (draft != null || version == null) {
                throw new BiException(ErrorCode.INVALID_REQUEST, "全量核验仅适用于指定版本的已保存草稿");
            }
            return ValidationView.of(service.validate(scope, key, version, true));
        }
        return ValidationView.of(service.validate(scope.tenant(), key, draft));
    }

    /** 仅在管理员主动发起时核对已发布版本。历史检查不作为当前数据的凭证。 */
    @PostMapping("/{key}/relation-audit")
    @Audited("dataset.relation-audit")
    public List<RelationAudit> auditPublishedRelations(
            @PathVariable String key, @RequestParam long version) {
        return service.recheckRelations(steward(), key, version, true);
    }

    @PostMapping("/{key}/publish")
    @Audited("dataset.publish")
    public PublishView publishDataset(
            @PathVariable String key,
            @RequestParam long version,
            @RequestParam(defaultValue = "false") boolean full) {
        Scope scope = steward();
        ModelingService.Published p =
                full
                        ? service.publish(scope, key, version, true)
                        : service.publish(scope.tenant(), scope.userId(), key, version);
        return new PublishView(
                service.get(scope.tenant(), key),
                p.modelVersion(),
                ValidationView.of(p.validation()));
    }

    @GetMapping("/{key}/activity")
    public List<AuditRecord> datasetActivity(
            @PathVariable String key, @RequestParam(defaultValue = "50") int limit) {
        Scope scope = steward();
        return audit.forTarget(scope.tenant(), "dataset.", key, limit);
    }

    private static Scope steward() {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return scope;
    }
}
