package io.staffos.dashboard;

import io.staffos.analysis.AnalysisCalculations.PivotSummary;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.dashboard.DashboardRecord.Status;
import io.staffos.dashboard.DashboardRecord.Visibility;
import io.staffos.dashboard.DashboardSpec.DimensionFilter;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.query.QueryService;
import io.staffos.query.acl.ExportGuard;
import io.staffos.query.compile.CompiledQuery;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.RowPolicy;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.DependentAssetProvider;
import io.staffos.semantic.service.DependentAssetProvider.AssetUse;
import io.staffos.semantic.service.SemanticRepository;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Dashboards: who may see and edit them, draft and publish, and per-widget data. */
public class DashboardService implements DependentAssetProvider {
    static final String ANALYST = "analyst";
    private static final String ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789";

    private java.util.function.BiConsumer<Scope, String> goalAccess =
            (s, id) -> {
                throw DashboardRules.invalid("widget", "目标进度不可用");
            };

    public void goalAccess(java.util.function.BiConsumer<Scope, String> guard) {
        goalAccess = guard;
    }

    private void checkGoal(Widget w, Scope scope) {
        if (w.goal()) {
            goalAccess.accept(scope, java.util.Objects.requireNonNull(w.goalRef()));
        }
    }

    private final DashboardStore store;
    private final SemanticRepository semantics;
    private final QueryService queries;
    private final ExportGuard exports;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public DashboardService(
            DashboardStore store,
            SemanticRepository semantics,
            QueryService queries,
            ExportGuard exports,
            Clock clock) {
        this.store = store;
        this.semantics = semantics;
        this.queries = queries;
        this.exports = exports;
        this.clock = clock;
    }

    /**
     * A dashboard in the list.
     *
     * @param id id
     * @param title title of the version the caller sees
     * @param owner creator
     * @param status draft, published or changed
     * @param visibility private or tenant
     * @param widgets widget count
     * @param canEdit the caller may edit it
     * @param updatedBy last editor
     * @param updatedAt last edit
     */
    public record DashboardSummary(
            String id,
            String title,
            String owner,
            Status status,
            Visibility visibility,
            int widgets,
            boolean canEdit,
            String updatedBy,
            Instant updatedAt) {}

    /**
     * A dashboard as the caller may see it.
     *
     * @param id id
     * @param owner creator
     * @param visibility private or tenant
     * @param status draft, published or changed
     * @param canEdit the caller may edit it
     * @param draft the draft (editors only)
     * @param published the published version
     * @param publishedVersion times published
     * @param publishedAt last publish
     * @param publishedBy last publisher
     * @param updatedBy last editor
     * @param updatedAt last edit
     * @param version optimistic lock version
     * @param rowFiltered dimensions whose values the caller sees only partly (row policies)
     * @param jumps dashboards its widgets lead to, by id; those the caller cannot open are left out
     */
    public record DashboardView(
            String id,
            String owner,
            Visibility visibility,
            Status status,
            boolean canEdit,
            @Nullable DashboardSpec draft,
            @Nullable DashboardSpec published,
            int publishedVersion,
            @Nullable Instant publishedAt,
            @Nullable String publishedBy,
            String updatedBy,
            Instant updatedAt,
            long version,
            Map<String, List<String>> rowFiltered,
            Map<String, DashboardJumps.JumpTarget> jumps) {}

    /**
     * A published version in the history.
     *
     * @param number publish count at the time
     * @param title the dashboard's title in that version
     * @param widgets widget count
     * @param publishedBy publisher
     * @param publishedAt publish time
     * @param current viewers see this version now
     */
    public record VersionSummary(
            int number,
            String title,
            int widgets,
            String publishedBy,
            Instant publishedAt,
            boolean current) {}

    /**
     * A published version to preview.
     *
     * @param number publish count at the time
     * @param content what was published
     * @param publishedBy publisher
     * @param publishedAt publish time
     * @param current viewers see this version now
     * @param problems widgets and filters that no longer work, and why
     * @param rowFiltered dimensions whose values the caller sees only partly (row policies)
     */
    public record VersionView(
            int number,
            DashboardSpec content,
            String publishedBy,
            Instant publishedAt,
            boolean current,
            List<String> problems,
            Map<String, List<String>> rowFiltered) {}

    /**
     * One widget's data.
     *
     * @param result the query result, computed with the caller's permissions
     * @param applied dimensions filtered by the dashboard's filters or linkage
     * @param ignored dimensions with a value set that this widget cannot be filtered by
     * @param timeFollowed whether the dashboard's time filter set its range
     * @param drill the drill-down the data was computed with, or null
     * @param notices calculated fields and subtotals left out of this result, and why
     * @param pivot how to lay the rows out as a crosstab, or null to show them as they are
     * @param options where the caller can drill next, or null when nowhere
     */
    public record WidgetData(
            QueryResult result,
            List<String> applied,
            List<String> ignored,
            boolean timeFollowed,
            DrillStep.@Nullable Drill drill,
            List<String> notices,
            @Nullable PivotData pivot,
            DrillStep.@Nullable DrillOptions options) {
        public WidgetData {
            notices = List.copyOf(notices);
        }

        WidgetData withOptions(DrillStep.@Nullable DrillOptions next) {
            return new WidgetData(
                    result, applied, ignored, timeFollowed, drill, notices, pivot, next);
        }

        /** Data without a drill-down. */
        public WidgetData(
                QueryResult result,
                List<String> applied,
                List<String> ignored,
                boolean timeFollowed) {
            this(result, applied, ignored, timeFollowed, null, List.of(), null, null);
        }
    }

    /**
     * A crosstab's layout for one result, after any drill-down.
     *
     * @param column result column whose values become columns
     * @param rows result columns that identify a row, coarsest first
     * @param flipped whether rows and columns are swapped
     * @param summaries subtotals computed with the viewer's permissions; empty when not shown
     */
    public record PivotData(
            String column, List<String> rows, boolean flipped, List<PivotSummary> summaries) {
        public PivotData {
            rows = List.copyOf(rows);
            summaries = List.copyOf(summaries);
        }
    }

    // ------------------------------------------------------------------ access

    /** Analysts, data stewards and admins build dashboards; viewers only view. */
    public static boolean canCreate(Scope s) {
        return s.isAdmin() || s.hasRole(Scope.DATA_STEWARD) || s.hasRole(ANALYST);
    }

    static boolean canEdit(DashboardRecord r, Scope s) {
        return r.tenant().equals(s.tenant()) && (s.isAdmin() || r.owner().equals(s.userId()));
    }

    static boolean canView(DashboardRecord r, Scope s) {
        return canEdit(r, s)
                || (r.tenant().equals(s.tenant())
                        && r.published() != null
                        && r.visibility() == Visibility.TENANT);
    }

    private DashboardRecord viewable(Scope s, String id) {
        DashboardRecord r = store.find(id).orElse(null);
        if (r == null || !canView(r, s)) {
            // Private dashboards of others read as missing, so ids cannot be probed.
            throw new BiException(ErrorCode.NOT_FOUND, "看板不存在或你没有查看权限");
        }
        return r;
    }

    private DashboardRecord editable(Scope s, String id) {
        DashboardRecord r = viewable(s, id);
        if (!canEdit(r, s)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "只有看板的创建人和平台管理员可以编辑");
        }
        return r;
    }

    private static void requireCreate(Scope s) {
        if (!canCreate(s)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "查看者不能新建或编辑看板");
        }
    }

    // ------------------------------------------------------------------ read

    public List<DashboardSummary> list(Scope s) {
        return store.list(s.tenant()).stream()
                .filter(r -> canView(r, s))
                .sorted(Comparator.comparing(DashboardRecord::updatedAt).reversed())
                .map(r -> {
                    boolean edit = canEdit(r, s);
                    DashboardSpec shown = edit ? r.draft() : r.visible();
                    return new DashboardSummary(
                            r.id(),
                            shown.title(),
                            r.owner(),
                            r.status(),
                            r.visibility(),
                            shown.widgets().size(),
                            edit,
                            r.updatedBy(),
                            r.updatedAt());
                })
                .toList();
    }

    public DashboardView get(Scope s, String id) {
        DashboardRecord r = viewable(s, id);
        boolean edit = canEdit(r, s);
        return new DashboardView(
                r.id(),
                r.owner(),
                r.visibility(),
                r.status(),
                edit,
                edit ? r.draft() : null,
                r.published(),
                r.publishedVersion(),
                r.publishedAt(),
                r.publishedBy(),
                r.updatedBy(),
                r.updatedAt(),
                r.version(),
                rowFiltered(r.visible(), s),
                DashboardJumps.targets(store, r, s));
    }

    private Map<String, List<String>> rowFiltered(DashboardSpec spec, Scope s) {
        Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        SemanticModel model = semantics.current(s);
        for (DimensionFilter f : spec.filters().dimensions()) {
            allowedValues(model, f.dimension(), s).ifPresent(v -> out.put(f.dimension(), v));
        }
        return out;
    }

    // ------------------------------------------------------------------ history

    /** Published versions, newest first; only for those who may edit the dashboard. */
    public List<VersionSummary> versions(Scope s, String id) {
        DashboardRecord r = historical(s, id);
        return store.versions(id).stream()
                .map(v ->
                        new VersionSummary(
                                v.number(),
                                v.content().title(),
                                v.content().widgets().size(),
                                v.publishedBy(),
                                v.publishedAt(),
                                v.number() == r.publishedVersion()))
                .toList();
    }

    public VersionView version(Scope s, String id, int number) {
        DashboardRecord r = historical(s, id);
        DashboardVersion v = version(id, number);
        return new VersionView(
                v.number(),
                v.content(),
                v.publishedBy(),
                v.publishedAt(),
                v.number() == r.publishedVersion(),
                problems(s, id, v.content()),
                rowFiltered(v.content(), s));
    }

    /** One widget's data as an old version would show it, with the caller's permissions of today. */
    public WidgetData versionData(
            Scope s, String id, int number, String widgetId, FilterState state) {
        historical(s, id);
        return data(version(id, number).content(), widgetId, state, s);
    }

    /**
     * Copies an old version into the draft; viewers see no change until it is published. Content is
     * kept as it was even when a metric it uses is gone, so the editor can repair that widget and
     * keep the others; publishing checks every widget again.
     */
    public DashboardRecord restore(Scope s, String id, int number, long version) {
        requireCreate(s);
        DashboardRecord r = historical(s, id);
        checkVersion(r, version);
        DashboardSpec content = version(id, number).content();
        content.widgets().forEach(w -> checkGoal(w, s));
        return write(r.withDraft(content, s.userId(), clock.instant()));
    }

    private DashboardRecord historical(Scope s, String id) {
        DashboardRecord r = viewable(s, id);
        if (!canEdit(r, s)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "只有看板的创建人和平台管理员可以查看和恢复历史版本");
        }
        return r;
    }

    private DashboardVersion version(String id, int number) {
        return store.version(id, number)
                .orElseThrow(() ->
                        new BiException(
                                ErrorCode.NOT_FOUND,
                                "第 "
                                        + number
                                        + " 版不存在或已清理，每个看板只保留最近 "
                                        + DashboardRules.MAX_VERSIONS
                                        + " 版"));
    }

    /** What stops this content from being published as it is, in the caller's words. */
    private List<String> problems(Scope s, String id, DashboardSpec spec) {
        SemanticModel model = semantics.current(s);
        List<String> out = new ArrayList<>();
        for (DimensionFilter f : spec.filters().dimensions()) {
            if (model.dimension(f.dimension()).isEmpty()) {
                out.add("筛选器「" + f.dimension() + "」：维度已不存在");
            }
        }
        for (Widget w : spec.widgets()) {
            String jump = DashboardJumps.problem(store, w, id, s);
            if (jump != null) {
                out.add("组件「" + name(w) + "」：" + jump);
            }
            if (w.query() != null) {
                try {
                    compile(w, model, s);
                } catch (BiException e) {
                    out.add(
                            e.code() == ErrorCode.PERMISSION_DENIED
                                    ? "组件「" + name(w) + "」：你没有查看这个组件数据的权限"
                                    : String.valueOf(e.getMessage()));
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ write

    public DashboardRecord create(Scope s, String title, @Nullable String description) {
        requireCreate(s);
        DashboardSpec spec = DashboardSpec.empty(title == null ? "" : title.strip(), description);
        DashboardRules.validate(spec, semantics.current(s));
        Instant now = clock.instant();
        DashboardRecord r =
                new DashboardRecord(
                        newId(),
                        s.tenant(),
                        s.userId(),
                        Visibility.PRIVATE,
                        spec,
                        null,
                        0,
                        null,
                        null,
                        Status.DRAFT,
                        now,
                        s.userId(),
                        now,
                        0);
        store.insert(r);
        return r;
    }

    public DashboardRecord save(Scope s, String id, long version, DashboardSpec draft) {
        requireCreate(s);
        DashboardRecord r = editable(s, id);
        checkVersion(r, version);
        DashboardSpec checked = check(s, id, draft, r.draft());
        return write(r.withDraft(checked, s.userId(), clock.instant()));
    }

    public DashboardRecord publish(Scope s, String id, long version) {
        requireCreate(s);
        DashboardRecord r = editable(s, id);
        checkVersion(r, version);
        if (r.draft().widgets().isEmpty()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "看板还没有组件，不能发布");
        }
        // The model may have changed since the draft was saved: compile every widget again.
        check(s, id, r.draft(), null);
        Instant now = clock.instant();
        DashboardRecord next = r.withPublished(s.userId(), now);
        DashboardVersion v =
                new DashboardVersion(next.publishedVersion(), next.draft(), s.userId(), now);
        return written(next, store.publish(next, v, DashboardRules.MAX_VERSIONS));
    }

    public DashboardRecord setVisibility(Scope s, String id, Visibility v) {
        DashboardRecord r = editable(s, id);
        return write(r.withVisibility(v, s.userId(), clock.instant()));
    }

    public void delete(Scope s, String id) {
        editable(s, id);
        store.delete(id);
    }

    /** Appends a widget to the draft, e.g. an answer from 问数. */
    public DashboardRecord addWidget(Scope s, String id, Widget widget) {
        requireCreate(s);
        DashboardRecord r = editable(s, id);
        Set<String> taken = new HashSet<>();
        r.draft().widgets().forEach(w -> taken.add(w.id()));
        Widget w = widget.withId(newWidgetId(taken));
        DashboardSpec next = check(s, id, r.draft().withWidget(w), r.draft());
        return write(r.withDraft(next, s.userId(), clock.instant()));
    }

    private DashboardRecord write(DashboardRecord next) {
        return written(next, store.update(next));
    }

    private DashboardRecord written(DashboardRecord next, boolean saved) {
        if (!saved) {
            long current = store.find(next.id()).map(DashboardRecord::version).orElse(-1L);
            throw new BiException(
                    ErrorCode.CONFLICT, "看板已被修改，请刷新后再编辑", Map.of("currentVersion", current));
        }
        return store.find(next.id()).orElseThrow();
    }

    private static void checkVersion(DashboardRecord r, long version) {
        if (r.version() != version) {
            throw new BiException(
                    ErrorCode.CONFLICT, "看板已被修改，请刷新后再编辑", Map.of("currentVersion", r.version()));
        }
    }

    /**
     * Validates, fills in defaults and compiles every widget whose query changed (all of them when
     * {@code previous} is null) with the editor's permissions. Jumps are checked the same way.
     */
    private DashboardSpec check(
            Scope s, String id, DashboardSpec spec, @Nullable DashboardSpec previous) {
        SemanticModel model = semantics.current(s);
        DashboardRules.validate(spec, model);
        List<Widget> widgets = new ArrayList<>();
        for (Widget w : spec.widgets()) {
            checkGoal(w, s);
            Widget n = DashboardRules.normalize(w, model);
            Optional<Widget> before = previous == null ? Optional.empty() : previous.widget(w.id());
            before.ifPresent(old -> DashboardRules.protectExisting(old, w));
            boolean unchanged =
                    before.isPresent() && java.util.Objects.equals(before.get().query(), n.query());
            if (n.query() != null && !unchanged) {
                compile(n, model, s);
            }
            boolean sameJump =
                    before.isPresent() && java.util.Objects.equals(before.get().jump(), n.jump());
            String jump = sameJump ? null : DashboardJumps.problem(store, n, id, s);
            if (jump != null) {
                throw DashboardRules.invalid("widgets." + n.id(), "组件「" + name(n) + "」：" + jump);
            }
            widgets.add(n);
        }
        return new DashboardSpec(
                spec.title().strip(),
                spec.description(),
                spec.filters(),
                widgets,
                spec.autoRefresh());
    }

    private CompiledQuery compile(Widget w, SemanticModel model, Scope s) {
        SemanticQuery q = java.util.Objects.requireNonNull(w.query());
        try {
            return queries.compile(q, model, s);
        } catch (BiException cause) {
            BiException e = DashboardReferences.explain(cause, q, model);
            throw new BiException(
                    e.code() == ErrorCode.PERMISSION_DENIED
                            ? ErrorCode.PERMISSION_DENIED
                            : ErrorCode.INVALID_REQUEST,
                    "组件「" + name(w) + "」：" + e.getMessage(),
                    Map.of("field", "widgets." + w.id()));
        }
    }

    private static String name(Widget w) {
        return w.title().isBlank() ? w.id() : w.title();
    }

    // ------------------------------------------------------------------ data

    /** One widget's data with the caller's filter values, computed with the caller's permissions. */
    public WidgetData data(Scope s, String id, String widgetId, FilterState state) {
        return data(s, id, widgetId, state, version -> {});
    }

    /** 只把通过访问检查的已发布版本交给诊断，忽略草稿与不存在的组件。 */
    public WidgetData data(
            Scope s,
            String id,
            String widgetId,
            FilterState state,
            java.util.function.IntConsumer observed) {
        DashboardRecord r = viewable(s, id);
        var spec = shown(r, s, state.draft());
        if (!state.draft()
                && r.published() != null
                && spec.widget(widgetId).filter(w -> w.query() != null).isPresent()) {
            observed.accept(r.publishedVersion());
        }
        return data(spec, widgetId, state, s);
    }

    private WidgetData data(DashboardSpec spec, String widgetId, FilterState state, Scope s) {
        Widget w =
                spec.widget(widgetId)
                        .orElseThrow(
                                () -> new BiException(ErrorCode.NOT_FOUND, "组件不存在：" + widgetId));
        return run(spec, w, state, s);
    }

    /** The version the caller reads: the draft (editors who ask for it) or the visible one. */
    private DashboardSpec shown(DashboardRecord r, Scope s, boolean draft) {
        if (draft) {
            if (!canEdit(r, s)) {
                throw new BiException(ErrorCode.PERMISSION_DENIED, "只有编辑者可以预览草稿");
            }
            return r.draft();
        }
        if (r.published() == null && !canEdit(r, s)) {
            throw new BiException(ErrorCode.NOT_FOUND, "看板不存在或你没有查看权限");
        }
        return r.visible();
    }

    /**
     * An exported workbook.
     *
     * @param fileName suggested file name
     * @param content the .xlsx bytes
     * @param widgets data widgets exported
     * @param failed widgets that could not be exported
     */
    public record ExportFile(String fileName, byte[] content, int widgets, int failed) {
        public ExportFile {
            content = content.clone();
        }

        @Override
        public byte[] content() {
            return content.clone();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof ExportFile f
                    && fileName.equals(f.fileName)
                    && java.util.Arrays.equals(content, f.content)
                    && widgets == f.widgets
                    && failed == f.failed;
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(
                    fileName, java.util.Arrays.hashCode(content), widgets, failed);
        }

        @Override
        public String toString() {
            return "ExportFile[" + fileName + ", " + content.length + " bytes]";
        }
    }

    /**
     * The whole dashboard as an Excel workbook, each widget computed with the caller's permissions
     * and filters (through the result cache). A widget that fails gets a sheet saying why.
     *
     * @param drills drill-down paths by widget id
     */
    public ExportFile export(
            Scope s, String id, FilterState state, Map<String, List<DrillStep>> drills) {
        return export(s, id, state, drills, version -> {});
    }

    public ExportFile export(
            Scope s,
            String id,
            FilterState state,
            Map<String, List<DrillStep>> drills,
            java.util.function.IntConsumer observed) {
        DashboardRecord r = viewable(s, id);
        if (!state.draft() && r.published() != null) {
            observed.accept(r.publishedVersion());
        }
        exports.require(s);
        DashboardSpec spec = shown(r, s, state.draft());
        for (String widgetId : drills.keySet()) {
            if (spec.widget(widgetId).isEmpty()) {
                throw new BiException(
                        ErrorCode.INVALID_REQUEST,
                        "组件不存在：" + widgetId,
                        Map.of("field", "drill." + widgetId));
            }
        }
        FilterState plain =
                new FilterState(
                        state.time(), state.dimensions(), state.linkage(), false, state.draft());
        if (spec.widgets().stream().anyMatch(Widget::goal)) {
            throw DashboardRules.invalid("widgets", "含经营目标的看板暂不支持整板导出");
        }
        List<DashboardExport.Part> parts = new ArrayList<>();
        int failed = 0;
        for (Widget w : spec.widgets()) {
            if (w.textual()) {
                continue;
            }
            try {
                WidgetData d =
                        run(spec, w, plain.withDrill(drills.getOrDefault(w.id(), List.of())), s);
                exports.check(d.result().lineage(), s);
                parts.add(new DashboardExport.Part(w, d, null));
            } catch (BiException e) {
                parts.add(new DashboardExport.Part(w, null, e.getMessage()));
                failed++;
            }
        }
        java.time.ZonedDateTime at = java.time.ZonedDateTime.now(clock);
        byte[] bytes =
                XlsxWriter.write(
                        DashboardExport.sheets(
                                spec, plain, parts, semantics.current(s), s.userId(), at));
        return new ExportFile(DashboardExport.fileName(spec, at), bytes, parts.size(), failed);
    }

    /** Data for a widget that is not saved yet, without dashboard filters (editor preview). */
    public WidgetData preview(Scope s, Widget widget) {
        requireCreate(s);
        SemanticModel model = semantics.current(s);
        Widget w = widget.withId("preview");
        DashboardRules.validateWidget(w);
        Widget n = DashboardRules.normalize(w, model);
        return run(DashboardSpec.empty("preview", null).withWidget(n), n, FilterState.NONE, s);
    }

    private WidgetData run(DashboardSpec spec, Widget w, FilterState state, Scope s) {
        SemanticModel model = semantics.current(s);
        if (w.goal()) {
            throw DashboardRules.invalid("widget", "请使用经营目标进度接口");
        }
        if (w.query() == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "文本组件没有数据");
        }
        CompiledQuery base;
        try {
            base = queries.compile(w.query(), model, s);
        } catch (BiException e) {
            if (e.code() == ErrorCode.PERMISSION_DENIED) {
                // A shared dashboard can hold metrics or fields this viewer may not read: say so
                // plainly
                // and keep the details for the audit, the rest of the dashboard still loads.
                throw new BiException(ErrorCode.PERMISSION_DENIED, "你没有查看这个组件数据的权限", e.details());
            }
            throw DashboardReferences.explain(e, w.query(), model);
        }
        WidgetQueries.Composed c = WidgetQueries.compose(spec, w, state, model, base.datasets());
        return WidgetExecution.run(queries, w, c, base, model, s)
                .withOptions(WidgetQueries.options(c, model, base.datasets(), s));
    }

    /** Values to offer in a dimension filter, limited to the rows the caller may see. */
    public List<String> filterValues(Scope s, String id, String dimension) {
        DashboardRecord r = viewable(s, id);
        // Editors pick values while setting filters up, before saving them; viewers only get the
        // dashboard's own filters. Either way the row policy limits the values.
        boolean onDashboard =
                canEdit(r, s)
                        || r.visible().filters().dimensions().stream()
                                .anyMatch(f -> f.dimension().equals(dimension));
        if (!onDashboard) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "看板没有「" + dimension + "」筛选器");
        }
        SemanticModel model = semantics.current(s);
        Dimension d =
                model.dimension(dimension)
                        .orElseThrow(
                                () -> new BiException(ErrorCode.NOT_FOUND, "维度不存在：" + dimension));
        List<String> all = d.values().stream().map(Dimension.DimensionValue::value).toList();
        Optional<List<String>> allowed = allowedValues(model, dimension, s);
        return allowed.map(a -> all.stream().filter(a::contains).toList()).orElse(all);
    }

    /** The values a row policy lets the caller see, or empty when no policy limits them. */
    static Optional<List<String>> allowedValues(SemanticModel model, String dimension, Scope s) {
        if (s.isAdmin()) {
            return Optional.empty();
        }
        for (RowPolicy p : model.rowPolicies()) {
            if (p.dimension().equals(dimension)) {
                return Optional.of(
                        List.copyOf(s.attributes().getOrDefault(p.attribute(), List.of())));
            }
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------ impact

    @Override
    public List<String> assetsUsing(String metricKey, String tenant) {
        SemanticModel model = semantics.forTenant(tenant);
        Set<String> names = new HashSet<>();
        names.add(metricKey);
        model.metric(metricKey).ifPresent(m -> names.addAll(namesOf(m)));
        List<String> out = new ArrayList<>();
        for (DashboardRecord r : store.list(tenant)) {
            DashboardSpec published = r.published();
            boolean uses =
                    r.draft().metricRefs().stream().anyMatch(names::contains)
                            || (published != null
                                    && published.metricRefs().stream().anyMatch(names::contains));
            if (uses) {
                out.add("看板：" + r.visible().title() + "（" + r.id() + "）");
            }
        }
        return out;
    }

    @Override
    public List<AssetUse> usesOf(String metricKey) {
        SemanticModel model = semantics.current();
        Set<String> names = new HashSet<>();
        names.add(metricKey);
        model.metric(metricKey).ifPresent(m -> names.addAll(namesOf(m)));
        List<AssetUse> out = new ArrayList<>();
        for (DashboardRecord r : store.list("*")) {
            DashboardSpec published = r.published();
            boolean uses =
                    r.draft().metricRefs().stream().anyMatch(names::contains)
                            || (published != null
                                    && published.metricRefs().stream().anyMatch(names::contains));
            if (uses) {
                out.add(
                        new AssetUse(
                                "dashboard",
                                r.id(),
                                r.visible().title(),
                                r.owner(),
                                r.tenant(),
                                published != null
                                        && r.visibility() == DashboardRecord.Visibility.TENANT));
            }
        }
        return out;
    }

    private static List<String> namesOf(Metric m) {
        List<String> out = new ArrayList<>(m.synonyms());
        out.add(m.name());
        return out;
    }

    // ------------------------------------------------------------------ ids

    private String newId() {
        return "db_" + randomText(10);
    }

    private String newWidgetId(Set<String> taken) {
        String id;
        do {
            id = "w" + randomText(6);
        } while (taken.contains(id));
        return id;
    }

    private String randomText(int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }
}
