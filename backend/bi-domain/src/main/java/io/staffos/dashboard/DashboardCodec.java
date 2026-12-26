package io.staffos.dashboard;

import io.staffos.analysis.AnalysisLayout.Calculation;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.dashboard.DashboardSpec.DimensionFilter;
import io.staffos.dashboard.DashboardSpec.Filters;
import io.staffos.dashboard.DashboardSpec.Layout;
import io.staffos.dashboard.DashboardSpec.TimeFilter;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.query.protocol.QueryParser;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads and writes dashboards as JSON. Widget queries go through the query protocol's own parser,
 * so a stored or submitted query is held to exactly the rules of {@code POST /query}; unknown keys
 * are rejected everywhere.
 */
public final class DashboardCodec {
    private static final Set<String> SPEC_KEYS =
            Set.of("title", "description", "filters", "widgets", "autoRefresh");
    private static final Set<String> WIDGET_KEYS =
            Set.of(
                    "id",
                    "kind",
                    "title",
                    "query",
                    "text",
                    "layout",
                    "followTime",
                    "linkage",
                    "calculations",
                    "pivot",
                    "jump",
                    "goalRef");
    private static final Set<String> STATE_KEYS =
            Set.of("time", "dimensions", "linkage", "refresh", "draft", "drill");

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final QueryParser parser;

    public DashboardCodec(QueryParser parser) {
        this.parser = parser;
    }

    // ------------------------------------------------------------------ write

    public String write(DashboardSpec spec) {
        return mapper.writeValueAsString(tree(spec));
    }

    /**
     * The dashboard as a JSON tree, queries in the semq/v1 format; the same shape the API returns.
     */
    public JsonNode tree(DashboardSpec spec) {
        return mapper.valueToTree(spec);
    }

    /** One widget as a JSON tree. */
    public JsonNode widgetTree(Widget w) {
        return mapper.valueToTree(w);
    }

    /** A query in the semq/v1 format that {@link QueryParser} reads back. */
    public JsonNode queryTree(SemanticQuery q) {
        return mapper.valueToTree(q);
    }

    // ------------------------------------------------------------------ read

    public DashboardSpec read(String json) {
        return spec(tree(json));
    }

    public JsonNode tree(String json) {
        try {
            return mapper.readTree(json);
        } catch (JacksonException e) {
            throw invalid("", "请求不是合法的 JSON");
        }
    }

    public DashboardSpec spec(JsonNode n) {
        object(n, "dashboard");
        keys(n, SPEC_KEYS, "dashboard");
        Filters filters = filters(n.get("filters"));
        List<Widget> widgets = new ArrayList<>();
        JsonNode ws = n.get("widgets");
        if (ws != null && !ws.isNull()) {
            array(ws, "widgets");
            for (JsonNode w : ws) {
                widgets.add(widget(w));
            }
        }
        JsonNode auto = n.get("autoRefresh");
        if (auto != null && !auto.isNull() && !auto.isInt()) {
            throw invalid("autoRefresh", "自动刷新间隔必须是整数分钟");
        }
        return new DashboardSpec(
                text(n, "title", ""),
                text(n, "description", ""),
                filters,
                widgets,
                auto == null || auto.isNull() ? 0 : auto.intValue());
    }

    private Filters filters(@Nullable JsonNode n) {
        if (n == null || n.isNull()) {
            return Filters.NONE;
        }
        object(n, "filters");
        keys(n, Set.of("time", "dimensions"), "filters");
        TimeFilter time = null;
        JsonNode t = n.get("time");
        if (t != null && !t.isNull()) {
            object(t, "filters.time");
            keys(t, Set.of("default"), "filters.time");
            time = new TimeFilter(range(t.get("default"), "filters.time.default"));
        }
        List<DimensionFilter> dims = new ArrayList<>();
        JsonNode ds = n.get("dimensions");
        if (ds != null && !ds.isNull()) {
            array(ds, "filters.dimensions");
            for (JsonNode d : ds) {
                object(d, "filters.dimensions");
                keys(d, Set.of("dimension", "default"), "filters.dimensions");
                dims.add(
                        new DimensionFilter(
                                text(d, "dimension", ""),
                                strings(d.get("default"), "filters.dimensions.default")));
            }
        }
        return new Filters(time, dims);
    }

    public Widget widget(JsonNode n) {
        object(n, "widget");
        keys(n, WIDGET_KEYS, "widget");
        String kind = text(n, "kind", "");
        JsonNode q = n.get("query");
        SemanticQuery query = null;
        if (q != null && !q.isNull()) {
            try {
                query = parser.parse(q);
            } catch (BiException e) {
                throw invalid("widget.query", "组件查询不正确：" + e.getMessage());
            }
        }
        Layout layout = null;
        JsonNode l = n.get("layout");
        if (l != null && !l.isNull()) {
            object(l, "widget.layout");
            keys(l, Set.of("w", "h", "box", "page"), "widget.layout");
            JsonNode w = l.get("w");
            if (w == null || !w.isInt()) {
                throw invalid("widget.layout", "组件宽度必须是整数");
            }
            var box = l.get("box");
            DashboardSpec.Position pos = null;
            if (box != null && !box.isNull()) {
                object(box, "widget.layout.box");
                keys(box, Set.of("x", "y", "rows"), "widget.layout.box");
                if (!box.path("x").isInt() || !box.path("y").isInt() || !box.path("rows").isInt()) {
                    throw invalid("widget.layout.box", "位置和高度必须是整数");
                }
                pos =
                        new DashboardSpec.Position(
                                box.get("x").asInt(),
                                box.get("y").asInt(),
                                box.get("rows").asInt());
            }
            layout = new Layout(w.intValue(), text(l, "h", ""), pos, text(l, "page", ""));
        }
        JsonNode text = n.get("text");
        return new Widget(
                text(n, "id", ""),
                kind,
                text(n, "title", ""),
                query,
                text == null || text.isNull() ? null : text(n, "text", ""),
                layout,
                bool(n, "followTime", true),
                bool(n, "linkage", true),
                calculations(n.get("calculations")),
                pivot(n.get("pivot")),
                jump(n.get("jump")),
                n.hasNonNull("goalRef") ? text(n, "goalRef", "") : null);
    }

    private static DashboardSpec.@Nullable Jump jump(@Nullable JsonNode n) {
        if (n == null || n.isNull()) {
            return null;
        }
        object(n, "widget.jump");
        keys(n, Set.of("dashboard"), "widget.jump");
        return new DashboardSpec.Jump(text(n, "dashboard", ""));
    }

    private static DashboardSpec.@Nullable Pivot pivot(@Nullable JsonNode n) {
        if (n == null || n.isNull()) {
            return null;
        }
        object(n, "widget.pivot");
        keys(n, Set.of("column", "total", "flipped"), "widget.pivot");
        return new DashboardSpec.Pivot(
                text(n, "column", ""), bool(n, "total", false), bool(n, "flipped", false));
    }

    private static List<Calculation> calculations(@Nullable JsonNode n) {
        String where = "widget.calculations";
        List<Calculation> out = new ArrayList<>();
        if (n == null || n.isNull()) {
            return out;
        }
        array(n, where);
        for (JsonNode c : n) {
            object(c, where);
            keys(c, Set.of("label", "metric", "op", "by", "window"), where);
            JsonNode window = c.get("window");
            if (window != null && !window.isNull() && !window.isInt()) {
                throw invalid(where, "窗口长度必须是整数");
            }
            out.add(
                    new Calculation(
                            text(c, "label", ""),
                            text(c, "metric", ""),
                            text(c, "op", ""),
                            strings(c.get("by"), where + ".by"),
                            window == null || window.isNull() ? null : window.intValue()));
        }
        return out;
    }

    public FilterState state(@Nullable JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) {
            return FilterState.NONE;
        }
        object(n, "state");
        keys(n, STATE_KEYS, "state");
        JsonNode t = n.get("time");
        TimeRange time = t == null || t.isNull() ? null : range(t, "time");
        return new FilterState(
                time,
                stringMap(n.get("dimensions"), "dimensions"),
                stringMap(n.get("linkage"), "linkage"),
                bool(n, "refresh", false),
                bool(n, "draft", false),
                drill(n.get("drill"), "drill"));
    }

    /** A drill-down path: {@code [{"dimension": "area", "value": "华东", "to": "province"}]}. */
    public List<DrillStep> drill(@Nullable JsonNode n, String where) {
        List<DrillStep> out = new ArrayList<>();
        if (n == null || n.isNull()) {
            return out;
        }
        array(n, where);
        if (n.size() > DrillStep.MAX_DEPTH) {
            throw invalid(where, "最多下钻 " + DrillStep.MAX_DEPTH + " 层");
        }
        for (JsonNode step : n) {
            object(step, where);
            keys(step, Set.of("dimension", "value", "to"), where);
            String to = text(step, "to", "");
            out.add(
                    new DrillStep(
                            text(step, "dimension", ""),
                            text(step, "value", ""),
                            to.isEmpty() ? null : to));
        }
        return out;
    }

    /**
     * What an export asks for.
     *
     * @param state filter values, as a widget's data request has them
     * @param drill drill-down paths by widget id
     */
    public record ExportRequest(FilterState state, Map<String, List<DrillStep>> drill) {
        public ExportRequest {
            drill = Map.copyOf(drill);
        }
    }

    /** {@code {"time":…, "dimensions":…, "linkage":…, "draft":…, "drill":{"w2":[…]}}}. */
    public ExportRequest exportRequest(@Nullable JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) {
            return new ExportRequest(FilterState.NONE, Map.of());
        }
        object(n, "export");
        keys(n, Set.of("time", "dimensions", "linkage", "draft", "drill"), "export");
        JsonNode t = n.get("time");
        FilterState state =
                new FilterState(
                        t == null || t.isNull() ? null : range(t, "time"),
                        stringMap(n.get("dimensions"), "dimensions"),
                        stringMap(n.get("linkage"), "linkage"),
                        false,
                        bool(n, "draft", false));
        return new ExportRequest(state, drills(n.get("drill")));
    }

    /** Drill-down paths by widget id, as the export request sends them. */
    public Map<String, List<DrillStep>> drills(@Nullable JsonNode n) {
        Map<String, List<DrillStep>> out = new LinkedHashMap<>();
        if (n == null || n.isNull()) {
            return out;
        }
        object(n, "drill");
        for (Map.Entry<String, JsonNode> e : n.properties()) {
            out.put(e.getKey(), drill(e.getValue(), "drill." + e.getKey()));
        }
        return out;
    }

    TimeRange range(@Nullable JsonNode n, String where) {
        if (n == null || n.isNull()) {
            throw invalid(where, "请选择时间范围");
        }
        object(n, where);
        keys(n, Set.of("relative", "n", "start", "end"), where);
        JsonNode count = n.get("n");
        if (count != null && !count.isNull() && !count.isInt()) {
            throw invalid(where, "N 必须是整数");
        }
        return new TimeRange(
                n.hasNonNull("relative") ? text(n, "relative", "") : null,
                count == null || count.isNull() ? null : count.intValue(),
                date(n.get("start"), where),
                date(n.get("end"), where));
    }

    private static @Nullable LocalDate date(@Nullable JsonNode n, String where) {
        if (n == null || n.isNull()) {
            return null;
        }
        try {
            return LocalDate.parse(n.asString());
        } catch (DateTimeParseException e) {
            throw invalid(where, "日期格式应为 yyyy-MM-dd");
        }
    }

    private static Map<String, List<String>> stringMap(@Nullable JsonNode n, String where) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (n == null || n.isNull()) {
            return out;
        }
        object(n, where);
        for (Map.Entry<String, JsonNode> e : n.properties()) {
            out.put(e.getKey(), strings(e.getValue(), where + "." + e.getKey()));
        }
        return out;
    }

    private static List<String> strings(@Nullable JsonNode n, String where) {
        if (n == null || n.isNull()) {
            return List.of();
        }
        array(n, where);
        List<String> out = new ArrayList<>();
        for (JsonNode v : n) {
            if (!v.isString()) {
                throw invalid(where, "取值必须是文本");
            }
            out.add(v.asString());
        }
        if (out.size() > 200) {
            throw invalid(where, "最多选择 200 个值");
        }
        return out;
    }

    private static String text(JsonNode n, String key, String fallback) {
        JsonNode v = n.get(key);
        if (v == null || v.isNull()) {
            return fallback;
        }
        if (!v.isString()) {
            throw invalid(key, key + " 必须是文本");
        }
        return v.asString();
    }

    private static boolean bool(JsonNode n, String key, boolean fallback) {
        JsonNode v = n.get(key);
        if (v == null || v.isNull()) {
            return fallback;
        }
        if (!v.isBoolean()) {
            throw invalid(key, key + " 必须是 true 或 false");
        }
        return v.booleanValue();
    }

    private static void object(JsonNode n, String where) {
        if (!n.isObject()) {
            throw invalid(where, where + " 必须是对象");
        }
    }

    private static void array(JsonNode n, String where) {
        if (!n.isArray()) {
            throw invalid(where, where + " 必须是数组");
        }
    }

    private static void keys(JsonNode n, Set<String> allowed, String where) {
        for (String k : n.propertyNames()) {
            if (!allowed.contains(k)) {
                throw invalid(where, where + " 不支持字段 " + k);
            }
        }
    }

    private static BiException invalid(String field, String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }
}
