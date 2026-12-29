package io.staffos.dashboard;

import static io.staffos.dashboard.DashboardSpec.BAR;
import static io.staffos.dashboard.DashboardSpec.KPI;
import static io.staffos.dashboard.DashboardSpec.LINE;
import static io.staffos.dashboard.DashboardSpec.PIVOT;
import static io.staffos.dashboard.DashboardSpec.TABLE;
import static io.staffos.dashboard.DashboardSpec.TEXT;

import io.staffos.analysis.AnalysisCalculations;
import io.staffos.analysis.LayoutQueries;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.dashboard.DashboardSpec.DimensionFilter;
import io.staffos.dashboard.DashboardSpec.Layout;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Shape rules for dashboards and widgets, and the defaults filled in before saving. */
public final class DashboardRules {
    public static final int MAX_WIDGETS = 30;
    public static final int MAX_DIMENSION_FILTERS = 5;
    public static final int MAX_TITLE = 64;
    public static final int MAX_TEXT = 2000;
    public static final int TABLE_ROWS = 200;
    public static final int BAR_DEFAULT_ROWS = 20;
    public static final int MAX_CHART_ROWS = 500;

    /** Published versions kept per dashboard, the current one included. */
    public static final int MAX_VERSIONS = 30;

    static final Set<String> KINDS = Set.of(KPI, LINE, BAR, TABLE, PIVOT, TEXT, "goalProgress");
    static final Set<Integer> WIDTHS = Set.of(3, 4, 6, 8, 12);
    static final Set<String> HEIGHTS = Set.of("S", "M", "L");
    static final Set<String> GRAINS = Set.of("day", "week", "month", "quarter");
    static final Set<String> COMPARES = Set.of("dod", "wow", "mom", "yoy", "pop");
    static final Set<String> RELATIVE =
            Set.of(
                    "today",
                    "yesterday",
                    "this_week",
                    "last_week",
                    "last_n_days",
                    "last_n_weeks",
                    "this_month",
                    "last_month",
                    "last_n_months",
                    "this_quarter",
                    "last_quarter",
                    "this_year",
                    "ytd",
                    "last_year");

    private DashboardRules() {}

    /** Checks the dashboard's shape; semantic checks (does the metric exist) come from compiling. */
    public static void validate(DashboardSpec spec, SemanticModel model) {
        String title = spec.title().strip();
        if (title.isEmpty() || title.length() > MAX_TITLE) {
            throw invalid("title", "看板名称为 1–" + MAX_TITLE + " 个字");
        }
        if (spec.description().length() > 500) {
            throw invalid("description", "描述最多 500 字");
        }
        if (spec.widgets().size() > MAX_WIDGETS) {
            throw invalid("widgets", "一个看板最多 " + MAX_WIDGETS + " 个组件");
        }
        if (!DashboardSpec.AUTO_REFRESH.contains(spec.autoRefresh())) {
            throw invalid("autoRefresh", "自动刷新只能是关闭或每 5/15/30/60 分钟");
        }
        validateFilters(spec, model);
        Set<String> ids = new HashSet<>();
        for (Widget w : spec.widgets()) {
            if (w.id().isBlank() || w.id().length() > 40 || !ids.add(w.id())) {
                throw invalid("widgets", "组件标识为空或重复：" + w.id());
            }
            validateWidget(w);
        }
        validatePositions(spec.widgets());
    }

    private static void validatePositions(List<Widget> widgets) {
        var occupied = new java.util.HashMap<String, Set<Integer>>();
        for (Widget w : widgets) {
            var l = w.layout();
            var box = l.box();
            if (box == null) {
                continue;
            }
            var cells = occupied.computeIfAbsent(l.page(), ignored -> new HashSet<>());
            for (int y = box.y(); y < box.y() + box.rows(); y++) {
                for (int x = box.x(); x < box.x() + l.w(); x++) {
                    if (!cells.add(y * 12 + x)) {
                        throw invalid("widgets", "同一页签中的组件不能重叠");
                    }
                }
            }
        }
    }

    private static void validateFilters(DashboardSpec spec, SemanticModel model) {
        if (spec.filters().time() != null) {
            checkRange(spec.filters().time().defaultRange(), "filters.time");
        }
        List<DimensionFilter> dims = spec.filters().dimensions();
        if (dims.size() > MAX_DIMENSION_FILTERS) {
            throw invalid("filters.dimensions", "最多 " + MAX_DIMENSION_FILTERS + " 个维度筛选器");
        }
        Set<String> seen = new HashSet<>();
        for (DimensionFilter f : dims) {
            if (model.dimension(f.dimension()).isEmpty()) {
                throw invalid("filters.dimensions", "维度不存在：" + f.dimension());
            }
            if (!seen.add(f.dimension())) {
                throw invalid("filters.dimensions", "维度筛选器重复：" + f.dimension());
            }
        }
    }

    /** Checks one widget's kind, size and query shape. */
    public static void validateWidget(Widget w) {
        String field = "widgets." + w.id();
        if (!KINDS.contains(w.kind())) {
            throw invalid(field, "不支持的组件类型：" + w.kind());
        }
        if (w.title().length() > MAX_TITLE) {
            throw invalid(field, "组件标题最多 " + MAX_TITLE + " 个字");
        }
        validateLayout(w.layout(), field);
        if (w.goal()) {
            validateGoal(w, field);
            return;
        }
        require(w.goalRef() == null, field, "普通组件不能携带目标引用");
        WidgetCalculations.validate(w, field);
        WidgetPivots.validate(w, field);
        DashboardSpec.Jump jump = w.jump();
        if (jump != null) {
            require(!w.textual(), field, "文本组件不能设置跳转");
            require(!jump.dashboard().isBlank(), field, "请选择要跳转的看板");
        }
        if (w.textual()) {
            String text = w.text();
            if (text == null || text.isBlank() || text.length() > MAX_TEXT) {
                throw invalid(field, "文本组件的内容为 1–" + MAX_TEXT + " 个字");
            }
            return;
        }
        SemanticQuery q = w.query();
        if (q == null) {
            throw invalid(field, "组件缺少查询");
        }
        int metrics = q.metrics().size();
        int dims = q.dimensions().size();
        TimeSpec time = q.time();
        if (time == null) {
            throw invalid(field, "请选择时间范围");
        }
        if (time.range() != null && !time.allRecords()) {
            checkRange(time.range(), field);
        }
        for (String c : time.compare()) {
            if (!COMPARES.contains(c)) {
                throw invalid(field, "不支持的对比方式：" + c);
            }
        }
        switch (w.kind()) {
            case KPI -> {
                require(metrics == 1 && dims == 0, field, "指标卡需要 1 个指标、不带维度");
                require(time.compare().size() <= 1, field, "指标卡最多 1 种对比");
            }
            case LINE -> {
                require(metrics >= 1 && metrics <= 3 && dims <= 1, field, "折线图需要 1–3 个指标、最多 1 个维度");
                require(
                        time.grain() != null && GRAINS.contains(time.grain()),
                        field,
                        "折线图需要按日、周、月或季度");
            }
            case BAR ->
                    require(
                            metrics >= 1 && metrics <= 3 && dims >= 1 && dims <= 2,
                            field,
                            "柱状图需要 1–3 个指标、1–2 个维度");
            case PIVOT ->
                    require(
                            metrics >= 1
                                    && metrics <= 5
                                    && dims >= 1
                                    && dims <= WidgetPivots.MAX_DIMENSIONS,
                            field,
                            "交叉表需要 1–5 个指标、1 个列维度和最多 3 个行维度");
            default ->
                    require(
                            metrics >= 1 && metrics <= 5 && dims <= 3,
                            field,
                            "表格需要 1–5 个指标、最多 3 个维度");
        }
        if (time.grain() != null && !GRAINS.contains(time.grain())) {
            throw invalid(field, "时间粒度只能是日、周、月或季度");
        }
    }

    private static void checkRange(@Nullable TimeRange r, String field) {
        if (r == null) {
            throw invalid(field, "请选择时间范围");
        }
        String relative = r.relative();
        if (relative != null) {
            if (!RELATIVE.contains(relative)) {
                throw invalid(field, "不支持的时间范围：" + relative);
            }
            Integer n = r.n();
            if (relative.startsWith("last_n_") && (n == null || n < 1 || n > 366)) {
                throw invalid(field, "最近 N 天 / 周 / 月 的 N 为 1–366");
            }
            return;
        }
        LocalDate start = r.start();
        LocalDate end = r.end();
        if (start == null || end == null || start.isAfter(end)) {
            throw invalid(field, "自定义时间范围的开始日期不能晚于结束日期");
        }
    }

    /** 累计、占比等按前 N 行计算，截短行数会改变结果，因此含计算字段时沿用分析的行数。 */
    private static int maxRows(Widget w, int plain) {
        return w.calculations().isEmpty() ? plain : AnalysisCalculations.PAGE_ROWS;
    }

    /** A fixed interval and an all-records query cannot be replaced by a dashboard period. */
    public static boolean canFollowTime(SemanticQuery query) {
        TimeSpec time = query.time();
        if (time == null || time.allRecords()) {
            return false;
        }
        TimeRange range = time.range();
        return range != null && range.relative() != null;
    }

    /** An old client may silently rebuild an unsupported query using only its metric keys. */
    static void protectExisting(Widget original, Widget proposed) {
        if (original.goal() && !java.util.Objects.equals(original.goalRef(), proposed.goalRef())) {
            throw invalid("widgets." + original.id(), "不可覆盖已有目标引用，请新增组件");
        }
        SemanticQuery q = original.query();
        if (q == null || !presentationOnly(q)) {
            return;
        }
        if (!q.equals(proposed.query())
                || !original.kind().equals(proposed.kind())
                || original.followTime() != proposed.followTime()
                || original.linkage() != proposed.linkage()
                || !original.calculations().equals(proposed.calculations())
                || !java.util.Objects.equals(original.pivot(), proposed.pivot())
                || !java.util.Objects.equals(original.jump(), proposed.jump())) {
            throw invalid("widgets." + original.id(), "此组件只能调整标题和布局，更换口径请另建组件");
        }
    }

    private static void validateGoal(Widget w, String field) {
        var ref = w.goalRef();
        require(
                ref != null
                        && ref.matches("gpr_[0-9a-f]{16}")
                        && w.query() == null
                        && w.text() == null
                        && !w.linkage()
                        && !w.followTime()
                        && w.jump() == null
                        && w.pivot() == null
                        && w.calculations().isEmpty()
                        && w.title().equals("经营目标进度"),
                field,
                "目标进度只允许使用已授权引用和独立时间范围");
    }

    private static boolean presentationOnly(SemanticQuery q) {
        TimeSpec time = q.time();
        TimeRange range = time == null ? null : time.range();
        return (range != null && !canFollowTime(q))
                || q.dataset() != null
                || q.metrics().stream()
                        .anyMatch(m ->
                                m.projection() != null || m.caliber() != null || m.alias() != null)
                || q.dimensions().stream().anyMatch(d -> d.level() != null || d.alias() != null)
                || q.orderBy().size() > 1
                || range != null && range.lastYear() != null
                || time != null
                        && (time.field() != null
                                || time.calendar() != null
                                || time.timezone() != null
                                || time.compare().size() > 1);
    }

    /** Fills in defaults: row limits by kind and a generated title when blank. */
    public static Widget normalize(Widget w, SemanticModel model) {
        SemanticQuery q = w.query();
        if (q == null) {
            return w;
        }
        Integer limit = q.limit();
        Integer next =
                switch (w.kind()) {
                    case TABLE ->
                            limit == null ? TABLE_ROWS : Math.min(limit, maxRows(w, TABLE_ROWS));
                    case PIVOT ->
                            limit == null
                                    ? AnalysisCalculations.PAGE_ROWS
                                    : Math.min(limit, AnalysisCalculations.PAGE_ROWS);
                    case BAR -> limit == null ? BAR_DEFAULT_ROWS : Math.min(limit, maxRows(w, 100));
                    case LINE ->
                            limit == null
                                    ? MAX_CHART_ROWS
                                    : Math.min(limit, maxRows(w, MAX_CHART_ROWS));
                    default -> limit;
                };
        SemanticQuery query =
                new SemanticQuery(
                        q.version() == null ? SemanticQuery.VERSION : q.version(),
                        q.dataset(),
                        q.metrics(),
                        q.derived(),
                        q.dimensions(),
                        q.filters(),
                        q.having(),
                        q.time(),
                        q.orderBy(),
                        next,
                        q.options());
        String title = w.title().isBlank() ? title(query, model) : w.title().strip();
        return new Widget(
                w.id(),
                w.kind(),
                title,
                query,
                null,
                w.layout(),
                w.followTime() && canFollowTime(q),
                w.linkage(),
                w.calculations(),
                w.pivot(),
                w.jump(),
                null);
    }

    /** "近8周各渠道GMV": time phrase, "各" + dimension names, metric names. */
    public static String title(SemanticQuery q, SemanticModel model) {
        StringBuilder sb = new StringBuilder();
        TimeSpec t = q.time();
        TimeRange range = t == null ? null : t.range();
        if (range != null) {
            sb.append(timePhrase(range));
        }
        String days = t == null ? null : t.days();
        if (days != null) {
            sb.append(LayoutQueries.says(days));
        }
        List<String> dims = new ArrayList<>();
        q.dimensions()
                .forEach(d ->
                        dims.add(
                                model.dimension(d.dimension())
                                        .map(x -> x.name())
                                        .orElse(d.dimension())));
        if (!dims.isEmpty()) {
            sb.append('各').append(String.join("各", dims));
        }
        var projected =
                q.metrics().stream()
                        .map(SemanticQuery.MetricRef::projection)
                        .filter(java.util.Objects::nonNull)
                        .findFirst();
        if (projected.isPresent()) {
            sb.append("average".equals(projected.get().operation()) ? "临时均值" : "条件子集");
            if (q.metrics().size() > 1) {
                sb.append(q.derived().isEmpty() ? "及其他指标" : "占比");
            }
            return sb.substring(0, Math.min(sb.length(), MAX_TITLE));
        }
        List<String> metrics = new ArrayList<>();
        q.metrics()
                .forEach(m ->
                        metrics.add(
                                calculated(
                                        q,
                                        m.metric(),
                                        model.metric(m.metric())
                                                .map(x -> x.name())
                                                .orElse(m.metric()))));
        boolean ratio =
                q.metrics().size() == 2
                        && q.derived().stream()
                                .anyMatch(d ->
                                        d.expr()
                                                .replace(" ", "")
                                                .equals(
                                                        "ratio("
                                                                + q.metrics().getFirst().metric()
                                                                + ","
                                                                + q.metrics().getLast().metric()
                                                                + ")"));
        sb.append(String.join(ratio ? "/" : "、", metrics));
        String s = sb.toString();
        return s.length() > MAX_TITLE ? s.substring(0, MAX_TITLE) : s;
    }

    /** GMV占比, 日均GMV when that is what the query shows. */
    private static String calculated(SemanticQuery q, String metric, String name) {
        for (SemanticQuery.Derived d : q.derived()) {
            if (d.expr().equals("share(" + metric + ")")) {
                return name + "占比";
            }
            if (d.expr().equals("daily(" + metric + ")")) {
                return "日均" + name;
            }
        }
        return name;
    }

    static String timePhrase(TimeRange r) {
        String relative = r.relative();
        if (relative == null) {
            return r.start() + "至" + r.end();
        }
        Integer n = r.n();
        return switch (relative) {
            case "all_records" -> "全部记录（按当前状态）";
            case "today" -> "今天";
            case "yesterday" -> "昨天";
            case "this_week" -> "本周";
            case "last_week" -> "上周";
            case "last_n_days" -> "近" + n + "天";
            case "last_n_weeks" -> "近" + n + "周";
            case "this_month" -> "本月";
            case "last_month" -> "上月";
            case "last_n_months" -> "近" + n + "个月";
            case "this_quarter" -> "本季度";
            case "last_quarter" -> "上季度";
            case "this_year", "ytd" -> "今年";
            case "last_year" -> "去年";
            default -> "";
        };
    }

    /** The widget kind that suits a query: a trend, a breakdown or a single number. */
    public static String kindFor(SemanticQuery q) {
        if (q.metrics().stream().anyMatch(m -> m.projection() != null)) {
            return TABLE;
        }
        TimeSpec t = q.time();
        if (t != null
                && t.grain() != null
                && GRAINS.contains(t.grain())
                && q.dimensions().size() <= 1) {
            return q.metrics().size() <= 3 ? LINE : TABLE;
        }
        if (!q.dimensions().isEmpty()) {
            return q.dimensions().size() <= 2 && q.metrics().size() <= 3 ? BAR : TABLE;
        }
        return q.metrics().size() == 1 ? KPI : TABLE;
    }

    private static void require(boolean ok, String field, String message) {
        if (!ok) {
            throw invalid(field, message);
        }
    }

    static BiException invalid(String field, String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }

    private static void validateLayout(Layout l, String field) {

        var box = l.box();
        String page = l.page();
        if (page != null
                && (page.length() > 32 || page.chars().anyMatch(Character::isISOControl))) {
            throw invalid(field, "页签名称最多 32 字");
        }
        if (box != null
                && (l.w() < 3
                        || l.w() > 12
                        || box.x() < 0
                        || box.x() > 12 - l.w()
                        || box.y() < 0
                        || box.y() > 999
                        || box.rows() < 4
                        || box.rows() > 24)) {
            throw invalid(field, "组件位置或尺寸超出画布");
        }
        if ((box == null && !WIDTHS.contains(l.w())) || !HEIGHTS.contains(l.h())) {
            throw invalid(field, "组件尺寸不正确");
        }
    }
}
