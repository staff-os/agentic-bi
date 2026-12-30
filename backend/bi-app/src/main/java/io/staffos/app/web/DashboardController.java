package io.staffos.app.web;

import io.staffos.agent.ClarificationOptions;
import io.staffos.agent.nlq.Alternatives;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionCheck;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.app.diagnostics.HealthObservations;
import io.staffos.app.intelligence.AnswerReuse;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.dashboard.DashboardCodec;
import io.staffos.dashboard.DashboardRecord.Visibility;
import io.staffos.dashboard.DashboardRules;
import io.staffos.dashboard.DashboardService;
import io.staffos.dashboard.DashboardService.DashboardSummary;
import io.staffos.dashboard.DashboardService.DashboardView;
import io.staffos.dashboard.DashboardService.ExportFile;
import io.staffos.dashboard.DashboardService.VersionSummary;
import io.staffos.dashboard.DashboardService.VersionView;
import io.staffos.dashboard.DashboardService.WidgetData;
import io.staffos.dashboard.DashboardSpec;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.dashboard.DrillStep;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Dashboards. Bodies that carry widgets are read as text and parsed by the dashboard codec, so a
 * widget query meets exactly the rules of {@code POST /query}.
 */
@RestController
@RequestMapping("/api/v1/dashboards")
public class DashboardController {
    private final HealthObservations observations;
    private final AnswerReuse reuse;
    private static final String XLSX =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private final DashboardService service;
    private final DashboardCodec codec;
    private final QuestionParser parser;
    private final SemanticRepository semantics;
    private final QueryService queries;
    private final Alternatives alternatives;
    private final QuestionCheck checks;

    public DashboardController(
            AnswerReuse reuse,
            DashboardService service,
            DashboardCodec codec,
            QuestionParser parser,
            SemanticRepository semantics,
            QueryService queries,
            HealthObservations observations,
            QuestionCheck checks) {
        this.checks = checks;
        this.observations = observations;
        this.reuse = reuse;
        this.service = service;
        this.codec = codec;
        this.parser = parser;
        this.semantics = semantics;
        this.queries = queries;
        this.alternatives = new Alternatives(new RuleBasedQuestionParser(queries));
    }

    /**
     * Title and description of a new dashboard.
     *
     * @param title title
     * @param description description
     */
    public record CreateDashboardRequest(String title, @Nullable String description) {}

    /**
     * Who may view the published version.
     *
     * @param visibility PRIVATE or TENANT
     */
    public record VisibilityRequest(Visibility visibility) {}

    /**
     * A question to turn into a widget.
     *
     * @param question the question
     */
    public record QuestionRequest(String question) {}

    /**
     * A widget made from a question, or what to ask instead.
     *
     * @param widget the widget, when the question was understood
     * @param clarify what to ask, when it was not
     * @param options ready-made questions to choose from
     */
    public record QuestionWidget(
            @Nullable Widget widget, @Nullable String clarify, List<String> options) {}

    /**
     * A widget's data.
     *
     * @param result rows, columns with calibers and lineage; SQL only for those allowed to see it
     * @param applied dimensions filtered by the dashboard's filters or linkage
     * @param ignored dimensions with a value set that this widget cannot be filtered by
     * @param timeFollowed whether the dashboard's time filter set its range
     * @param drill the drill-down the data was computed with, or null
     * @param notices calculated fields and subtotals left out of this result, and why
     * @param pivot how to lay the rows out as a crosstab, or null to show them as they are
     * @param options where the caller can drill next, or null when nowhere
     */
    public record DataView(
            QueryResult result,
            List<String> applied,
            List<String> ignored,
            boolean timeFollowed,
            DrillStep.@Nullable Drill drill,
            List<String> notices,
            DashboardService.@Nullable PivotData pivot,
            DrillStep.@Nullable DrillOptions options) {}

    /**
     * What the caller may do, so the UI can hide actions instead of failing them.
     *
     * @param canCreate the caller may build dashboards and add answers to them
     */
    public record Capabilities(boolean canCreate) {}

    @GetMapping("/capabilities")
    public Capabilities capabilities() {
        return new Capabilities(DashboardService.canCreate(CurrentScope.get()));
    }

    @GetMapping
    public List<DashboardSummary> listDashboards() {
        return service.list(CurrentScope.get());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Audited("dashboard.create")
    public DashboardView createDashboard(@RequestBody CreateDashboardRequest request) {
        Scope scope = CurrentScope.get();
        String id = service.create(scope, request.title(), request.description()).id();
        return service.get(scope, id);
    }

    @GetMapping("/{id}")
    @Audited("dashboard.view")
    public DashboardView getDashboard(@PathVariable String id) {
        return service.get(CurrentScope.get(), id);
    }

    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Audited("dashboard.save")
    public DashboardView saveDashboard(
            @PathVariable String id, @RequestParam long version, @RequestBody String draft) {
        Scope scope = CurrentScope.get();
        DashboardSpec spec = codec.read(draft);
        service.save(scope, id, version, spec);
        return service.get(scope, id);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Audited("dashboard.delete")
    public void deleteDashboard(@PathVariable String id) {
        service.delete(CurrentScope.get(), id);
    }

    @PostMapping("/{id}/publish")
    @Audited("dashboard.publish")
    public DashboardView publishDashboard(@PathVariable String id, @RequestParam long version) {
        Scope scope = CurrentScope.get();
        service.publish(scope, id, version);
        return service.get(scope, id);
    }

    /** What each publish showed, newest first; for those who may edit the dashboard. */
    @GetMapping("/{id}/versions")
    public List<VersionSummary> listDashboardVersions(@PathVariable String id) {
        return service.versions(CurrentScope.get(), id);
    }

    @GetMapping("/{id}/versions/{number}")
    @Audited("dashboard.view-version")
    public VersionView getDashboardVersion(@PathVariable String id, @PathVariable int number) {
        return service.version(CurrentScope.get(), id, number);
    }

    @PostMapping(
            path = "/{id}/versions/{number}/widgets/{widget}/data",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    public DataView versionWidgetData(
            @PathVariable String id,
            @PathVariable int number,
            @PathVariable String widget,
            @RequestBody String state) {
        Scope scope = CurrentScope.get();
        return view(
                service.versionData(scope, id, number, widget, codec.state(codec.tree(state))),
                scope);
    }

    /** Copies an old version into the draft; it reaches viewers only when published. */
    @PostMapping("/{id}/versions/{number}/restore")
    @Audited("dashboard.restore")
    public DashboardView restoreDashboardVersion(
            @PathVariable String id, @PathVariable int number, @RequestParam long version) {
        Scope scope = CurrentScope.get();
        service.restore(scope, id, number, version);
        return service.get(scope, id);
    }

    @PutMapping("/{id}/visibility")
    @Audited("dashboard.visibility")
    public DashboardView setVisibility(
            @PathVariable String id, @RequestBody VisibilityRequest request) {
        Scope scope = CurrentScope.get();
        if (request.visibility() == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请选择可见范围");
        }
        service.setVisibility(scope, id, request.visibility());
        return service.get(scope, id);
    }

    @PostMapping(path = "/{id}/widgets", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Audited("dashboard.add-widget")
    public DashboardView addWidget(
            @PathVariable String id,
            @RequestBody String widget,
            @RequestHeader(value = "X-BI-Reuse-Preview", required = false)
                    @Nullable String preview) {
        Scope scope = CurrentScope.get();
        var candidate = codec.widget(codec.tree(widget));
        if (preview == null) {
            service.addWidget(scope, id, candidate);
        } else {
            reuse.addWidget(scope, preview, id, candidate);
        }
        return service.get(scope, id);
    }

    @PostMapping(path = "/{id}/widgets/{widget}/data", consumes = MediaType.APPLICATION_JSON_VALUE)
    public DataView widgetData(
            @PathVariable String id,
            @PathVariable String widget,
            @RequestBody String state,
            @RequestHeader(value = "X-BI-Load", required = false) @Nullable String batch) {
        Scope scope = CurrentScope.get();
        return observations.capture(
                scope,
                id,
                batch,
                "WIDGET",
                observer ->
                        view(
                                service.data(
                                        scope,
                                        id,
                                        widget,
                                        codec.state(codec.tree(state)),
                                        observer),
                                scope));
    }

    /**
     * The whole dashboard as an Excel workbook with the caller's filters, drill-downs and
     * permissions: a summary sheet, then one sheet per data widget.
     */
    @PostMapping(path = "/{id}/export", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Audited("dashboard.export")
    public ResponseEntity<byte[]> export(
            @PathVariable String id, @RequestBody(required = false) @Nullable String body) {
        DashboardCodec.ExportRequest request =
                codec.exportRequest(body == null || body.isBlank() ? null : codec.tree(body));
        Scope scope = CurrentScope.get();
        ExportFile file =
                observations.capture(
                        scope,
                        id,
                        null,
                        "EXPORT",
                        observer ->
                                service.export(
                                        scope, id, request.state(), request.drill(), observer));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(XLSX))
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(file.fileName(), StandardCharsets.UTF_8)
                                .build()
                                .toString())
                .body(file.content());
    }

    @GetMapping("/{id}/filters/{dimension}/values")
    public List<String> filterValues(@PathVariable String id, @PathVariable String dimension) {
        return service.filterValues(CurrentScope.get(), id, dimension);
    }

    @PostMapping(path = "/widgets/preview", consumes = MediaType.APPLICATION_JSON_VALUE)
    public DataView previewWidget(@RequestBody String widget) {
        Scope scope = CurrentScope.get();
        return view(service.preview(scope, codec.widget(codec.tree(widget))), scope);
    }

    /** The question parser of 问数 fills in a widget; the editor shows it for review. */
    @PostMapping("/widgets/from-question")
    public QuestionWidget widgetFromQuestion(@RequestBody QuestionRequest request) {
        Scope scope = CurrentScope.get();
        if (!DashboardService.canCreate(scope)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "查看者不能新建或编辑看板");
        }
        String question = request.question() == null ? "" : request.question().strip();
        if (question.isEmpty() || question.length() > 500) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请用一句话描述想看的数据（最多 500 字）");
        }
        SemanticModel model = semantics.current(scope);
        ParseOutcome outcome = parser.parse(question, model, scope);
        if (outcome instanceof ParseOutcome.Clarify c) {
            var checked = ClarificationOptions.widget(question, c, model, scope, queries);
            return new QuestionWidget(null, checked.question(), checked.questions(question));
        }
        ParseOutcome.Understood understood = (ParseOutcome.Understood) outcome;
        SemanticQuery q = understood.query();
        var issue = checks.verify(queries, question, model, scope, null, q);
        if (issue != null) {
            return new QuestionWidget(null, issue.question(), List.of());
        }
        var failure = compileError(q, model, scope);
        if (failure != null && "TIME_RANGE_REQUIRED".equals(failure.details().get("reason"))) {
            return new QuestionWidget(null, failure.getMessage(), List.of());
        }
        if (failure != null && failure.code() == ErrorCode.INCOMPATIBLE_GRAIN) {
            // 与问数一致，指标和维度不能组合时给出可直接生成的改问。
            ParseOutcome.Clarify c =
                    alternatives.clarify(
                            question,
                            understood,
                            model,
                            model,
                            scope,
                            f -> answerable(f, model, scope));
            var checked = ClarificationOptions.allowed(question, c, model, scope, queries);
            return new QuestionWidget(null, checked.question(), checked.questions(question));
        }
        String kind = DashboardRules.kindFor(q);
        // 空时间对象表示按业务自动确定周期，保留自动语义供每次查看时按查看人权限重新计算。
        if (q.time() == null) {
            q = q.withTime(new TimeSpec(null, null, null, List.of(), null, null));
        }
        Widget w =
                DashboardRules.normalize(
                        new Widget("new", kind, "", q, null, null, true, true), model);
        return new QuestionWidget(w, null, List.of());
    }

    private boolean answerable(QuestionFrame f, SemanticModel model, Scope scope) {
        return compileError(f.toQuery(), model, scope) == null;
    }

    private @Nullable BiException compileError(SemanticQuery q, SemanticModel model, Scope scope) {
        try {
            queries.compile(q, model, scope);
            return null;
        } catch (BiException e) {
            return e;
        }
    }

    private static DataView view(WidgetData d, Scope scope) {
        QueryResult r = Access.canSeeSql(scope) ? d.result() : QueryController.masked(d.result());
        return new DataView(
                r,
                d.applied(),
                d.ignored(),
                d.timeFollowed(),
                d.drill(),
                d.notices(),
                d.pivot(),
                d.options());
    }
}
