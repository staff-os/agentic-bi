package io.aibi.dashboard;

import io.aibi.common.BiException;
import io.aibi.common.ErrorCode;
import io.aibi.dashboard.DashboardSpec.DimensionFilter;
import io.aibi.dashboard.DashboardSpec.Widget;
import io.aibi.query.protocol.FilterNode;
import io.aibi.query.protocol.SemanticQuery;
import io.aibi.query.protocol.TimeSpec;
import io.aibi.query.protocol.TimeSpec.TimeRange;
import io.aibi.semantic.model.Dataset;
import io.aibi.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.Collection;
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
      SemanticQuery query, List<String> applied, List<String> ignored, boolean timeFollowed) {}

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
    List<String> applied = new ArrayList<>();
    List<String> ignored = new ArrayList<>();
    List<FilterNode> leaves = new ArrayList<>();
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
    if (widget.followTime() && timeFilter != null && time != null && range != null) {
      time =
          new TimeSpec(
              time.field(), time.grain(), range, time.compare(), time.timezone(), time.calendar());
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
            base.dimensions(),
            filters,
            base.having(),
            time,
            base.orderBy(),
            base.limit(),
            options);
    return new Composed(q, applied, ignored, followed);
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
    state
        .linkage()
        .forEach((dim, vals) -> {
          if (!linkable.contains(dim)) {
            throw new BiException(
                ErrorCode.INVALID_REQUEST,
                "看板上没有可按「" + dim + "」联动的组件",
                Map.of("field", "linkage." + dim));
          }
          if (!vals.isEmpty() && !own.contains(dim)) {
            // A clicked value is the most specific choice: it replaces the filter on that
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
