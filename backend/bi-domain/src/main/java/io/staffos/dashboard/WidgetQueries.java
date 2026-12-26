package io.staffos.dashboard;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.dashboard.DashboardSpec.DimensionFilter;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Applies a dashboard's filters and the viewer's filter values to one widget's query. */
public final class WidgetQueries {

    private WidgetQueries() {}

    /**
     * A widget query ready to run.
     *
     * @param query the query with filters applied
     * @param applied dimensions whose filter or linkage narrowed the query
     * @param ignored dimensions with a value set that this widget's datasets do not carry
     * @param timeFollowed whether the dashboard's time filter set the range
     */
    public record Composed(
            SemanticQuery query,
            List<String> applied,
            List<String> ignored,
            boolean timeFollowed,
            DrillStep.@Nullable Drill drill) {}

    /**
     * Builds the query for a widget.
     *
     * @param spec the dashboard
     * @param widget a widget of it with a query
     * @param state the viewer's filter values
     * @param model the semantic model
     * @param datasets the datasets the widget's query reads (from compiling it)
     * @throws BiException INVALID_REQUEST when the state names a dimension the dashboard does not
     *     filter or link on
     */
    public static Composed compose(
            DashboardSpec spec,
            Widget widget,
            FilterState state,
            SemanticModel model,
            Collection<String> datasets) {
        SemanticQuery base = widget.query();
        if (base == null) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "文本组件没有数据");
        }
        Map<String, List<String>> values = values(spec, state, widget);
        Drilled drilled = drill(base, state.drill(), model, datasets);
        List<String> applied = new ArrayList<>();
        List<String> ignored = new ArrayList<>();
        List<FilterNode> leaves = new ArrayList<>();
        if (drilled != null) {
            // A drilled value is the viewer's most specific choice on that dimension: it replaces
            // the
            // dashboard filter and any linkage on it.
            for (DrillStep step : drilled.drill().path()) {
                values.keySet()
                        .removeIf(k -> dimensionKey(model, k).orElse(k).equals(step.dimension()));
            }
            leaves.addAll(drilled.leaves());
        }
        values.forEach((dim, vals) -> {
            if (vals.isEmpty()) {
                return;
            }
            if (carries(model, datasets, dim)) {
                leaves.add(FilterNode.leaf(dim, "in", List.copyOf(vals)));
                applied.add(dim);
            } else {
                ignored.add(dim);
            }
        });
        FilterNode filters = combine(base.filters(), leaves);

        TimeSpec time = base.time();
        boolean followed = false;
        TimeRange range = state.time();
        DashboardSpec.TimeFilter timeFilter = spec.filters().time();
        if (range == null && timeFilter != null) {
            range = timeFilter.defaultRange();
        }
        if (widget.followTime()
                && DashboardRules.canFollowTime(base)
                && timeFilter != null
                && time != null
                && range != null) {
            time =
                    new TimeSpec(
                            time.field(),
                            time.grain(),
                            range,
                            time.compare(),
                            time.timezone(),
                            time.calendar(),
                            time.days());
            followed = true;
        }
        SemanticQuery.Options options = base.options();
        if (state.refresh()) {
            SemanticQuery.Options o = base.effectiveOptions();
            options = new SemanticQuery.Options(o.rollup(), o.nullFill(), "bypass", o.timeoutMs());
        }
        SemanticQuery q =
                new SemanticQuery(
                        base.version(),
                        base.dataset(),
                        base.metrics(),
                        base.derived(),
                        drilled == null ? base.dimensions() : drilled.dimensions(),
                        filters,
                        base.having(),
                        time,
                        drilled == null ? base.orderBy() : drilled.orderBy(),
                        base.limit(),
                        options);
        return new Composed(
                q, applied, ignored, followed, drilled == null ? null : drilled.drill());
    }

    private record Drilled(
            List<SemanticQuery.DimensionRef> dimensions,
            List<SemanticQuery.OrderBy> orderBy,
            List<FilterNode> leaves,
            DrillStep.Drill drill) {}

    /**
     * Rewrites the widget's dimensions for a drill-down: the clicked dimension is replaced by the
     * last one on the path and every step becomes an {@code in} filter.
     */
    private static @Nullable Drilled drill(
            SemanticQuery base,
            List<DrillStep> path,
            SemanticModel model,
            Collection<String> datasets) {
        if (path.isEmpty()) {
            return null;
        }
        if (path.size() > DrillStep.MAX_DEPTH) {
            throw DashboardRules.invalid("drill", "最多下钻 " + DrillStep.MAX_DEPTH + " 层");
        }
        String first = dimensionKey(model, path.get(0).dimension()).orElse(path.get(0).dimension());
        int index = -1;
        for (int i = 0; i < base.dimensions().size(); i++) {
            String ref = base.dimensions().get(i).dimension();
            if (dimensionKey(model, ref).orElse(ref).equals(first)) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            throw DashboardRules.invalid("drill", "这个组件不按「" + label(model, first) + "」展示，不能从这里下钻");
        }
        List<DrillStep> resolved = new ArrayList<>();
        List<FilterNode> leaves = new ArrayList<>();
        // 其余维度仍在展示，走过的维度已固定为一个取值，再按它们展示没有意义。
        Set<String> used = new HashSet<>();
        base.dimensions()
                .forEach(d -> used.add(dimensionKey(model, d.dimension()).orElse(d.dimension())));
        String current = first;
        for (DrillStep step : path) {
            String key = dimensionKey(model, step.dimension()).orElse(step.dimension());
            if (!key.equals(current)) {
                throw DashboardRules.invalid(
                        "drill", "下钻路径不连续：「" + label(model, key) + "」不是上一层展示的维度");
            }
            if (step.value().isBlank()) {
                throw DashboardRules.invalid("drill", "下钻的取值不能为空");
            }
            String child = next(model, key, step.to(), datasets);
            if (!used.add(child)) {
                throw DashboardRules.invalid(
                        "drill", "「" + label(model, child) + "」已在展示或已经下钻过，请选择其他维度");
            }
            resolved.add(new DrillStep(key, step.value(), child));
            leaves.add(FilterNode.leaf(key, "in", List.of(step.value())));
            current = child;
        }
        SemanticQuery.DimensionRef old = base.dimensions().get(index);
        List<SemanticQuery.DimensionRef> dims = new ArrayList<>(base.dimensions());
        dims.set(index, SemanticQuery.DimensionRef.of(current));
        String at = current;
        List<SemanticQuery.OrderBy> order =
                base.orderBy().stream()
                        .map(o ->
                                o.field().equals(old.dimension()) || o.field().equals(old.alias())
                                        ? new SemanticQuery.OrderBy(at, o.desc())
                                        : o)
                        .toList();
        return new Drilled(dims, order, leaves, new DrillStep.Drill(resolved, current));
    }

    /** Dimensions one level finer than {@code key} that every one of the datasets carries. */
    public static List<String> children(
            SemanticModel model, String key, Collection<String> datasets) {
        return model.dimensions().stream()
                .filter(d -> key.equals(d.parent()))
                .map(d -> d.key())
                .filter(k -> carries(model, datasets, k))
                .toList();
    }

    /** The dimension a step leads to: the one asked for, or the only child. */
    private static String next(
            SemanticModel model, String key, @Nullable String to, Collection<String> datasets) {
        List<String> options = children(model, key, datasets);
        if (to != null) {
            String target = dimensionKey(model, to).orElse(to);
            if (!carries(model, datasets, target)) {
                throw DashboardRules.invalid(
                        "drill", "这个组件的数据没有「" + label(model, target) + "」，不能按它下钻");
            }
            return target;
        }
        if (options.isEmpty()) {
            throw DashboardRules.invalid("drill", "「" + label(model, key) + "」没有可下钻的下级维度");
        }
        if (options.size() > 1) {
            throw DashboardRules.invalid("drill", "「" + label(model, key) + "」有多个下级维度，请指定下钻到哪一个");
        }
        return options.get(0);
    }

    /**
     * Where the viewer can drill from a widget's current query, or null when the path is full. A
     * dimension the viewer may not read, or only masked, can neither be clicked nor drilled to: a
     * masked value cannot be filtered on.
     */
    static DrillStep.@Nullable DrillOptions options(
            Composed composed, SemanticModel model, Collection<String> datasets, Scope scope) {
        DrillStep.Drill drill = composed.drill();
        List<DrillStep> path = drill == null ? List.of() : drill.path();
        if (path.size() >= DrillStep.MAX_DEPTH) {
            return null;
        }
        List<String> shown =
                composed.query().dimensions().stream()
                        .map(d -> dimensionKey(model, d.dimension()).orElse(d.dimension()))
                        .toList();
        // 只能沿同一条路径继续下钻。
        List<String> from =
                shown.stream()
                        .filter(k -> drill == null || k.equals(drill.at()))
                        .filter(k -> readable(model, datasets, k, scope))
                        .toList();
        if (from.isEmpty()) {
            return null;
        }
        Set<String> used = new HashSet<>(shown);
        path.forEach(s -> used.add(s.dimension()));
        List<String> to =
                model.dimensions().stream()
                        .filter(d ->
                                !used.contains(d.key())
                                        && readable(model, datasets, d.key(), scope))
                        .sorted(Comparator.comparing(d -> !from.contains(d.parent())))
                        .map(d -> d.key())
                        .toList();
        return new DrillStep.DrillOptions(from, to);
    }

    private static boolean readable(
            SemanticModel model, Collection<String> datasets, String key, Scope scope) {
        return carries(model, datasets, key)
                && model.dimension(key)
                        .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                        .isPresent()
                && datasets.stream()
                        .flatMap(ds -> model.dataset(ds).stream())
                        .flatMap(ds -> ds.fieldForDimension(key).stream())
                        .allMatch(f -> f.sensitivity() <= scope.clearance());
    }

    private static String label(SemanticModel model, String key) {
        return model.dimension(key).map(d -> d.name()).orElse(key);
    }

    /**
     * Filter and linkage values by dimension, checked against what the dashboard allows. A widget
     * broken down by a linked dimension (the clicked chart among them) keeps all its values, so the
     * click narrows the other widgets and not the one that shows the choice.
     */
    static Map<String, List<String>> values(DashboardSpec spec, FilterState state, Widget widget) {
        Set<String> own = new HashSet<>();
        SemanticQuery wq = widget.query();
        if (wq != null) {
            wq.dimensions().forEach(d -> own.add(d.dimension()));
        }
        Map<String, List<String>> out = new LinkedHashMap<>();
        Set<String> filterDims = new LinkedHashSet<>();
        for (DimensionFilter f : spec.filters().dimensions()) {
            filterDims.add(f.dimension());
            List<String> v = state.dimensions().get(f.dimension());
            out.put(f.dimension(), v == null ? f.defaults() : v);
        }
        for (String dim : state.dimensions().keySet()) {
            if (!filterDims.contains(dim)) {
                throw new BiException(
                        ErrorCode.INVALID_REQUEST,
                        "看板没有「" + dim + "」筛选器",
                        Map.of("field", "dimensions." + dim));
            }
        }
        Set<String> linkable = linkableDimensions(spec);
        state.linkage()
                .forEach((dim, vals) -> {
                    if (!linkable.contains(dim)) {
                        throw new BiException(
                                ErrorCode.INVALID_REQUEST,
                                "看板上没有可按「" + dim + "」联动的组件",
                                Map.of("field", "linkage." + dim));
                    }
                    if (!vals.isEmpty() && !own.contains(dim)) {
                        // A clicked value is the most specific choice: it replaces the filter on
                        // that
                        // dimension.
                        out.put(dim, vals);
                    }
                });
        return out;
    }

    /** Dimensions of widgets that allow click linkage. */
    public static Set<String> linkableDimensions(DashboardSpec spec) {
        Set<String> out = new LinkedHashSet<>();
        for (Widget w : spec.widgets()) {
            SemanticQuery q = w.query();
            if (w.linkage() && q != null) {
                q.dimensions().forEach(d -> out.add(d.dimension()));
            }
        }
        return out;
    }

    /**
     * Whether every dataset carries the dimension. A dimension referenced by name or synonym is
     * resolved to its key first.
     */
    public static boolean carries(SemanticModel model, Collection<String> datasets, String dim) {
        Optional<String> key = dimensionKey(model, dim);
        if (key.isEmpty() || datasets.isEmpty()) {
            return false;
        }
        for (String ds : datasets) {
            Optional<Dataset> d = model.dataset(ds);
            if (d.isEmpty() || d.get().fieldForDimension(key.get()).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    static Optional<String> dimensionKey(SemanticModel model, String ref) {
        if (model.dimension(ref).isPresent()) {
            return Optional.of(ref);
        }
        return model.dimensions().stream()
                .filter(d -> d.name().equals(ref) || d.synonyms().contains(ref))
                .map(d -> d.key())
                .findFirst();
    }

    private static @Nullable FilterNode combine(@Nullable FilterNode own, List<FilterNode> extra) {
        if (extra.isEmpty()) {
            return own;
        }
        List<FilterNode> all = new ArrayList<>();
        if (own != null) {
            all.add(own);
        }
        all.addAll(extra);
        return all.size() == 1 ? all.get(0) : FilterNode.and(all);
    }
}
