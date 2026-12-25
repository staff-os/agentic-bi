package io.staffos.analysis;

import io.staffos.analysis.LayoutQueries.FromQuery;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.RowPolicy;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.DependentAssetProvider;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Runs analyses under the viewer's permissions and keeps saved ones. Saved analyses that use a
 * metric take part in its impact analysis, so their owners hear about caliber changes.
 */
public final class AnalysisService implements DependentAssetProvider {

    /** Saved analyses per person. */
    public static final int MAX_PER_OWNER = 100;

    /** Longest title. */
    public static final int MAX_TITLE = 60;

    /** Longest description. */
    public static final int MAX_DESCRIPTION = 500;

    static final String ANALYST = "analyst";

    private final SemanticRepository semantics;
    private final QueryService queries;
    private final AnalysisStore store;
    private final Clock clock;

    public AnalysisService(
            SemanticRepository semantics, QueryService queries, AnalysisStore store, Clock clock) {
        this.semantics = semantics;
        this.queries = queries;
        this.store = store;
        this.clock = clock;
    }

    /**
     * A run: the query the layout stands for and its result.
     *
     * @param query semantic query, for adding to a dashboard
     * @param result rows under the viewer's permissions
     */
    public record AnalysisRun(
            SemanticQuery query,
            QueryResult result,
            List<AnalysisCalculations.PivotSummary> summaries) {}

    /**
     * A saved analysis in a list.
     *
     * @param id analysis id
     * @param title title
     * @param description description
     * @param owner who saved it
     * @param shared shared with the tenant
     * @param layout what was picked, for a one-line summary
     * @param updatedAt last change
     * @param mine whether the viewer owns it
     */
    public record AnalysisSummary(
            String id,
            String title,
            String description,
            String owner,
            boolean shared,
            AnalysisLayout layout,
            Instant updatedAt,
            boolean mine) {}

    /**
     * A saved analysis opened by someone.
     *
     * @param id analysis id
     * @param title title
     * @param description description
     * @param owner who saved it
     * @param shared shared with the tenant
     * @param layout layout trimmed to what the viewer can use
     * @param dropped what was trimmed, in plain words
     * @param updatedAt last change, to send back when saving
     * @param editable whether the viewer may save over it
     */
    public record OpenedAnalysis(
            String id,
            String title,
            String description,
            String owner,
            boolean shared,
            AnalysisLayout layout,
            List<String> dropped,
            Instant updatedAt,
            boolean editable) {
        public OpenedAnalysis {
            dropped = List.copyOf(dropped);
        }
    }

    /**
     * What to save.
     *
     * @param title title, at most {@value AnalysisService#MAX_TITLE} characters
     * @param description description
     * @param layout layout
     * @param shared share with the tenant
     * @param updatedAt the version being replaced; ignored when creating
     */
    public record SaveAnalysis(
            String title,
            @Nullable String description,
            AnalysisLayout layout,
            boolean shared,
            @Nullable Instant updatedAt) {
        public SaveAnalysis {
            title = title == null ? "" : title.strip();
            description = description == null ? "" : description.strip();
        }
    }

    // ------------------------------------------------------------------ the workbench

    /** The field panel. */
    public AnalysisFields.FieldPanel fields(Scope scope) {
        return AnalysisFields.of(semantics.current(scope), scope);
    }

    /** Runs a layout. */
    public AnalysisRun run(AnalysisLayout layout, Scope scope) {
        SemanticModel model = semantics.current(scope);
        LayoutCheck.validate(layout, model, scope);
        SemanticQuery q = LayoutQueries.toQuery(layout);
        if (layout.column() == null && layout.calculations().isEmpty()) {
            return new AnalysisRun(q, queries.execute(q, scope), List.of());
        }
        var calculations = new AnalysisCalculations(queries, scope, q, layout.calculations());
        return new AnalysisRun(q, calculations.result(), calculations.pivot(layout));
    }

    /** The layout for a query, such as an answer's, trimmed to what the viewer can use. */
    public FromQuery fromQuery(SemanticQuery query, Scope scope) {
        FromQuery raw = LayoutQueries.fromQuery(query);
        FromQuery pruned = LayoutCheck.prune(raw.layout(), semantics.current(scope), scope);
        List<String> dropped = new java.util.ArrayList<>(raw.dropped());
        dropped.addAll(pruned.dropped());
        return new FromQuery(pruned.layout(), dropped);
    }

    /** Values to pick from for a dimension filter, limited by the viewer's row policy. */
    public List<String> values(String dimension, Scope scope) {
        SemanticModel model = semantics.current(scope);
        Dimension d =
                model.dimension(dimension)
                        .filter(x -> SemanticSearch.visible(model, x.domain(), scope))
                        .orElseThrow(
                                () -> new BiException(ErrorCode.NOT_FOUND, "维度不存在：" + dimension));
        List<String> all = d.values().stream().map(Dimension.DimensionValue::value).toList();
        if (scope.isAdmin()) {
            return all;
        }
        for (RowPolicy p : model.rowPolicies()) {
            if (p.dimension().equals(dimension)) {
                List<String> allowed = scope.attributes().getOrDefault(p.attribute(), List.of());
                return all.stream().filter(allowed::contains).toList();
            }
        }
        return all;
    }

    // ------------------------------------------------------------------ saved analyses

    /** The viewer's own analyses, or those others shared with the tenant. */
    public List<AnalysisSummary> list(Scope scope, boolean sharedWithMe) {
        return store.list(scope.tenant()).stream()
                .filter(r ->
                        sharedWithMe
                                ? r.shared() && !r.owner().equals(scope.userId())
                                : r.owner().equals(scope.userId()))
                .sorted(Comparator.comparing(AnalysisRecord::updatedAt).reversed())
                .map(r ->
                        new AnalysisSummary(
                                r.id(),
                                r.title(),
                                r.description(),
                                r.owner(),
                                r.shared(),
                                r.layout(),
                                r.updatedAt(),
                                r.owner().equals(scope.userId())))
                .toList();
    }

    /** Opens a saved analysis the viewer may read. */
    public OpenedAnalysis open(String id, Scope scope) {
        AnalysisRecord r = readable(id, scope);
        FromQuery pruned = LayoutCheck.prune(r.layout(), semantics.current(scope), scope);
        return new OpenedAnalysis(
                r.id(),
                r.title(),
                r.description(),
                r.owner(),
                r.shared(),
                pruned.layout(),
                pruned.dropped(),
                r.updatedAt(),
                r.owner().equals(scope.userId()));
    }

    /** Saves a new analysis. */
    public OpenedAnalysis create(Scope scope, SaveAnalysis s) {
        requireSaver(scope);
        List<AnalysisRecord> mine =
                store.list(scope.tenant()).stream()
                        .filter(r -> r.owner().equals(scope.userId()))
                        .toList();
        if (mine.size() >= MAX_PER_OWNER) {
            throw new BiException(
                    ErrorCode.INVALID_REQUEST, "每人最多保存 " + MAX_PER_OWNER + " 个分析，请先删除不用的");
        }
        check(scope, s, mine, null);
        Instant now = now();
        AnalysisRecord r =
                new AnalysisRecord(
                        Ids.newId("an"),
                        scope.tenant(),
                        scope.userId(),
                        s.title(),
                        s.description(),
                        s.layout(),
                        s.shared(),
                        now,
                        now);
        store.insert(r);
        return open(r.id(), scope);
    }

    /** Saves over an analysis the viewer owns. */
    public OpenedAnalysis update(Scope scope, String id, SaveAnalysis s) {
        AnalysisRecord r = owned(id, scope);
        Instant expected = s.updatedAt();
        if (expected == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "缺少 updatedAt");
        }
        List<AnalysisRecord> mine =
                store.list(scope.tenant()).stream()
                        .filter(x -> x.owner().equals(scope.userId()))
                        .toList();
        check(scope, s, mine, id);
        AnalysisRecord next = r.edited(s.title(), s.description(), s.layout(), now());
        if (s.shared() != r.shared()) {
            next = next.sharing(s.shared(), next.updatedAt());
        }
        if (!store.update(next, expected)) {
            throw conflict();
        }
        return open(id, scope);
    }

    /** Shares or unshares an analysis the viewer owns. */
    public OpenedAnalysis share(Scope scope, String id, boolean shared) {
        AnalysisRecord r = owned(id, scope);
        if (!store.update(r.sharing(shared, now()), r.updatedAt())) {
            throw conflict();
        }
        return open(id, scope);
    }

    /** Deletes an analysis the viewer owns (or any in the tenant, for an admin). */
    public void delete(Scope scope, String id) {
        AnalysisRecord r = readable(id, scope);
        if (!r.owner().equals(scope.userId()) && !scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "只有创建人可以删除这个分析");
        }
        store.delete(r.id());
    }

    /** Whether the viewer may save analyses: analysts, data stewards and admins. */
    public static boolean canSave(Scope s) {
        return s.isAdmin() || s.hasRole(Scope.DATA_STEWARD) || s.hasRole(ANALYST);
    }

    // ------------------------------------------------------------------ impact

    @Override
    public List<String> assetsUsing(String metricKey, String tenant) {
        return store.all().stream()
                .filter(r -> r.tenant().equals(tenant) && r.shared())
                .filter(r -> r.layout().metrics().contains(metricKey))
                .map(r -> "分析：" + r.title() + "（" + r.id() + "）")
                .toList();
    }

    @Override
    public List<AssetUse> usesOf(String metricKey) {
        return store.all().stream()
                .filter(r -> r.layout().metrics().contains(metricKey))
                .map(r ->
                        new AssetUse(
                                "analysis", r.id(), r.title(), r.owner(), r.tenant(), r.shared()))
                .toList();
    }

    // ------------------------------------------------------------------ helpers

    private void check(
            Scope scope, SaveAnalysis s, List<AnalysisRecord> mine, @Nullable String self) {
        if (s.title().isEmpty()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请填写标题");
        }
        if (s.title().length() > MAX_TITLE) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "标题最多 " + MAX_TITLE + " 个字");
        }
        String description = s.description();
        if (description != null && description.length() > MAX_DESCRIPTION) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "说明最多 " + MAX_DESCRIPTION + " 个字");
        }
        boolean taken =
                mine.stream().anyMatch(r -> r.title().equals(s.title()) && !r.id().equals(self));
        if (taken) {
            throw new BiException(ErrorCode.CONFLICT, "你已经有一个叫「" + s.title() + "」的分析");
        }
        LayoutCheck.validate(s.layout(), semantics.current(scope), scope);
    }

    private AnalysisRecord readable(String id, Scope scope) {
        Optional<AnalysisRecord> found =
                store.get(id)
                        .filter(r -> r.tenant().equals(scope.tenant()))
                        .filter(r ->
                                r.shared() || r.owner().equals(scope.userId()) || scope.isAdmin());
        return found.orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "分析不存在或没有共享给你"));
    }

    private AnalysisRecord owned(String id, Scope scope) {
        AnalysisRecord r = readable(id, scope);
        if (!r.owner().equals(scope.userId())) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "只有创建人可以修改这个分析，可以另存为自己的分析");
        }
        return r;
    }

    private static void requireSaver(Scope scope) {
        if (!canSave(scope)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "查看者不能保存分析");
        }
    }

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "这个分析刚被修改过，请刷新后再保存");
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
