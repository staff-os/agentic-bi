package io.staffos.dashboard;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.staffos.analysis.AnalysisLayout.Calculation;
import io.staffos.common.Copies;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * What a dashboard shows: its widgets in layout order and its global filters.
 *
 * @param title title
 * @param description description
 * @param filters global filters with their defaults
 * @param widgets widgets in layout order
 * @param autoRefresh minutes between automatic reloads for viewers, 0 for off
 */
public record DashboardSpec(
        String title, String description, Filters filters, List<Widget> widgets, int autoRefresh) {

    /** Automatic reload intervals in minutes; 0 turns it off. */
    public static final List<Integer> AUTO_REFRESH = List.of(0, 5, 15, 30, 60);

    public DashboardSpec {
        description = description == null ? "" : description;
        filters = filters == null ? Filters.NONE : filters;
        widgets = Copies.list(widgets);
    }

    /** A dashboard without automatic reload. */
    public DashboardSpec(String title, String description, Filters filters, List<Widget> widgets) {
        this(title, description, filters, widgets, 0);
    }

    /** An empty dashboard. */
    public static DashboardSpec empty(String title, @Nullable String description) {
        return new DashboardSpec(
                title, description == null ? "" : description, Filters.NONE, List.of());
    }

    public Optional<Widget> widget(String id) {
        return widgets.stream().filter(w -> w.id().equals(id)).findFirst();
    }

    /** The same dashboard with one more widget at the end. */
    public DashboardSpec withWidget(Widget w) {
        List<Widget> next = new ArrayList<>(widgets);
        next.add(w);
        return new DashboardSpec(title, description, filters, next, autoRefresh);
    }

    /** Metric references of every widget, as written. */
    public List<String> metricRefs() {
        List<String> out = new ArrayList<>();
        for (Widget w : widgets) {
            SemanticQuery q = w.query();
            if (q != null) {
                q.metrics().forEach(m -> out.add(m.metric()));
            }
        }
        return out;
    }

    /**
     * Global filters.
     *
     * @param time the time filter, or null when the dashboard has none
     * @param dimensions dimension filters, at most five
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Filters(@Nullable TimeFilter time, List<DimensionFilter> dimensions) {
        public static final Filters NONE = new Filters(null, List.of());

        public Filters {
            dimensions = Copies.list(dimensions);
        }
    }

    /**
     * The time filter.
     *
     * @param defaultRange range shown when the dashboard opens
     */
    public record TimeFilter(@JsonProperty("default") TimeRange defaultRange) {}

    /**
     * A dimension filter.
     *
     * @param dimension semantic dimension key
     * @param defaults values selected when the dashboard opens; empty means all
     */
    public record DimensionFilter(
            String dimension, @JsonProperty("default") List<String> defaults) {
        public DimensionFilter {
            defaults = Copies.list(defaults);
        }
    }

    /**
     * A widget.
     *
     * @param id id unique in the dashboard
     * @param kind kpi, line, bar, table, pivot or text
     * @param title title; generated from the query when blank
     * @param query semantic query (all kinds but text)
     * @param text text of a text widget
     * @param layout width and height
     * @param followTime whether the dashboard's time filter replaces the query's range
     * @param linkage whether clicking its dimension values filters the other widgets
     * @param calculations fields computed over a table's rows, brought in from an analysis
     * @param pivot how a crosstab is laid out; null for other kinds
     * @param goalRef 目标进度引用，不保存计划金额或组织名称
     * @param jump the dashboard this widget leads to, or null
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Widget(
            String id,
            String kind,
            String title,
            @Nullable SemanticQuery query,
            @Nullable String text,
            Layout layout,
            boolean followTime,
            boolean linkage,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Calculation> calculations,
            @Nullable Pivot pivot,
            @Nullable Jump jump,
            @Nullable String goalRef) {
        public boolean goal() {
            return "goalProgress".equals(kind);
        }

        public Widget {
            calculations = Copies.list(calculations);
            title = title == null ? "" : title;
            layout = layout == null ? Layout.defaultFor(kind) : layout;
        }

        /** A widget that is not a crosstab. */
        public Widget(
                String id,
                String kind,
                String title,
                @Nullable SemanticQuery query,
                @Nullable String text,
                Layout layout,
                boolean followTime,
                boolean linkage,
                List<Calculation> calculations) {
            this(
                    id,
                    kind,
                    title,
                    query,
                    text,
                    layout,
                    followTime,
                    linkage,
                    calculations,
                    null,
                    null,
                    null);
        }

        /** A widget without calculated fields. */
        public Widget(
                String id,
                String kind,
                String title,
                @Nullable SemanticQuery query,
                @Nullable String text,
                Layout layout,
                boolean followTime,
                boolean linkage) {
            this(id, kind, title, query, text, layout, followTime, linkage, List.of());
        }

        /** A text widget has no query. */
        public boolean textual() {
            return TEXT.equals(kind);
        }

        /** The same widget with another id. */
        public Widget withId(String newId) {
            return new Widget(
                    newId,
                    kind,
                    title,
                    query,
                    text,
                    layout,
                    followTime,
                    linkage,
                    calculations,
                    pivot,
                    jump,
                    goalRef);
        }
    }

    /**
     * How a crosstab spreads its query's rows.
     *
     * @param column the query dimension whose values become columns; the others stay rows
     * @param total whether to show subtotals and totals, computed again for every viewer
     * @param flipped whether rows and columns are swapped
     */
    public record Pivot(String column, boolean total, boolean flipped) {}

    /**
     * Another dashboard a widget leads to; the viewer's filters and the clicked value go along.
     *
     * @param dashboard id of the dashboard to open
     */
    public record Jump(String dashboard) {}

    /**
     * Grid size.
     *
     * @param w columns out of 12: 3, 4, 6, 8 or 12
     * @param h height: S, M or L
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Layout(int w, String h, @Nullable Position box, @Nullable String page) {
        public Layout(int w, String h) {
            this(w, h, null, null);
        }

        public Layout {
            page =
                    page == null || page.isBlank() || page.strip().equals("首页")
                            ? null
                            : page.strip();
        }

        static Layout defaultFor(@Nullable String kind) {
            if (KPI.equals(kind)) {
                return new Layout(3, "S");
            }
            if (LINE.equals(kind) || BAR.equals(kind)) {
                return new Layout(6, "M");
            }
            return new Layout(12, TEXT.equals(kind) ? "S" : "M");
        }
    }

    /** 自由布局使用零起点的列、行和占用行数。 */
    public record Position(int x, int y, int rows) {}

    public static final String KPI = "kpi";
    public static final String LINE = "line";
    public static final String BAR = "bar";
    public static final String TABLE = "table";
    public static final String PIVOT = "pivot";
    public static final String TEXT = "text";
}
