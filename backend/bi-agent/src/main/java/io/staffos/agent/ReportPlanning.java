package io.staffos.agent;

import io.staffos.agent.nlq.Dates;
import io.staffos.agent.nlq.Extra;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.plan.TaskGraph;
import io.staffos.agent.tool.Fmt;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.skill.Skill;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 从当前可查询的业务模型生成指标和拆解参数，编译校验不执行取数。 */
final class ReportPlanning {
    private final QueryService queries;
    private volatile @Nullable AttributionGraph graph;

    ReportPlanning(QueryService queries) {
        this.queries = queries;
    }

    /** 启用按关系补全归因计划，默认不使用。 */
    void use(AttributionGraph attribution) {
        this.graph = attribution;
    }

    Map<String, Object> variables(
            Skill skill,
            @Nullable QuestionFrame f,
            SemanticModel model,
            Scope scope,
            Map<String, Object> options) {
        boolean report = skill.name().equals("weekly-business-report");
        ReportPeriod every = ReportPeriod.of(options);
        Map<String, Object> vars = report ? period(every) : period(f);
        List<String> metrics =
                options.containsKey("metrics")
                        ? keys(options, "metrics", 10)
                        : f == null ? List.of() : f.metrics();
        var filters = f == null ? Map.<String, List<String>>of() : f.filters();
        var excluded = f == null ? Map.<String, List<String>>of() : f.excluded();
        if (report && metrics.isEmpty() && !options.containsKey("metrics")) {
            metrics =
                    model.metrics().stream()
                            .filter(m -> SemanticSearch.queryable(model, m, scope))
                            .map(m -> m.key())
                            .filter(k -> canDrill(model, scope, k, List.of(), filters, excluded))
                            .limit(3)
                            .toList();
        }
        if (metrics.isEmpty()
                || metrics.stream()
                        .anyMatch(k -> !canDrill(model, scope, k, List.of(), filters, excluded))) {
            throw new BiException(ErrorCode.INVALID_QUERY, "请选择当前有权查询且支持对比的指标");
        }
        String metric = metrics.getFirst();
        vars.put("metrics", metrics);
        vars.put("metric", metric);
        vars.put("metric_name", model.metric(metric).orElseThrow().name());
        String template = String.valueOf(options.getOrDefault("template", "detail"));
        if (!List.of("detail", "summary").contains(template)) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "未知报告模板");
        }
        var dims = drillDimensions(f, model, scope, options, metric, filters, excluded);
        vars.put("dimension_names", dimensionNames(model, dims));
        vars.put("template", template);
        vars.put("dimensions", template.equals("summary") ? List.of() : dims);
        String title = String.valueOf(options.getOrDefault("title", every.title())).strip();
        if (title.isEmpty()
                || title.length() > 100
                || title.contains("\r")
                || title.contains("\n")) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "报告标题应为 1–100 个字符");
        }
        vars.put("title", title);
        complete(skill, vars, f, model, scope, options.containsKey("dimensions"));
        if (skill.name().equals("anomaly-attribution") && canGoDeeper(model, metric, vars)) {
            vars.put("layered", List.of(metric));
        }
        return vars;
    }

    /** 只有可加指标的贡献能逐层相乘，并且至少要有第二个维度或下级维度可拆。 */
    private static boolean canGoDeeper(
            SemanticModel model, String metric, Map<String, Object> vars) {
        boolean additive =
                model.metric(metric)
                        .map(Metric::defaultCaliber)
                        .flatMap(model::caliber)
                        .filter(c -> c.additivity() == Additivity.ADDITIVE)
                        .isPresent();
        if (!additive || !(vars.get("dimensions") instanceof List<?> dims) || dims.isEmpty()) {
            return false;
        }
        return dims.size() > 1
                || model.dimensions().stream()
                        .anyMatch(d -> d.parent() != null && dims.contains(d.parent()));
    }

    /** 归因至少需要两个可比的完整期间。显式日期优先，未点明对比粒度才采用完整周。 */
    static TimeSpec.TimeRange analysisRange(QuestionFrame frame) {
        var asked = frame.asked();
        if (asked != null) {
            return asked;
        }
        var period =
                switch (String.valueOf(frame.compare())) {
                    case "dod" -> "yesterday";
                    case "mom", "yoy" -> "last_month";
                    case "pop" -> throw new BiException(ErrorCode.INVALID_QUERY, "等长对比需要先明确本期");
                    default -> "last_week";
                };
        return TimeSpec.TimeRange.relative(period, null);
    }

    /** 时间范围与对比方式。相对时间和起止日期只给一种，Planner 会省略值为空的参数。 */
    private Map<String, Object> period(@Nullable QuestionFrame f) {
        Dates dates = f == null ? null : f.dates();
        String range = f == null ? ReportPeriod.WEEK.range() : analysisRange(f).relative();
        String compare =
                f != null && f.compare() != null
                        ? f.compare()
                        : dates == null
                                ? defaultCompare(f, range)
                                : dates.previous(queries.today());
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("range", dates == null ? range : null);
        vars.put("n", f == null ? null : f.n());
        vars.put("start", dates == null ? null : dates.start().toString());
        vars.put("end", dates == null ? null : dates.end().toString());
        vars.put("compare", compare);
        vars.put("compare_label", Fmt.compare(compare));
        return vars;
    }

    private static Map<String, Object> period(ReportPeriod every) {
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("range", every.range());
        vars.put("compare", every.compare());
        vars.put("compare_label", Fmt.compare(every.compare()));
        return vars;
    }

    /** 按目录关系补充归因步骤。{@code chosen} 表示维度由用户选定，此时不再增加维度。 */
    private void complete(
            Skill skill,
            Map<String, Object> vars,
            @Nullable QuestionFrame f,
            SemanticModel model,
            Scope scope,
            boolean chosen) {
        AttributionGraph attribution = graph;
        if (attribution == null || f == null || !skill.name().equals("anomaly-attribution")) {
            return;
        }
        String metric = String.valueOf(vars.get("metric"));
        var found =
                attribution.additions(
                        vars,
                        f,
                        model,
                        scope,
                        chosen,
                        key ->
                                canDrill(
                                        model,
                                        scope,
                                        metric,
                                        List.of(key),
                                        f.filters(),
                                        f.excluded()));
        AttributionGraph.apply(vars, found, model);
    }

    private static Map<String, String> dimensionNames(SemanticModel model, List<String> dims) {
        Map<String, String> names = new LinkedHashMap<>();
        for (String key : dims) {
            names.put(key, model.dimension(key).map(Dimension::name).orElse(key));
        }
        return names;
    }

    private List<String> drillDimensions(
            @Nullable QuestionFrame f,
            SemanticModel model,
            Scope scope,
            Map<String, Object> options,
            String metric,
            Map<String, List<String>> filters,
            Map<String, List<String>> excluded) {
        List<String> dims = new ArrayList<>();
        if (options.containsKey("dimensions")) {
            for (String key : keys(options, "dimensions", 5)) {
                if (!canDrill(model, scope, metric, List.of(key), filters, excluded)) {
                    throw new BiException(ErrorCode.INVALID_QUERY, "所选维度不能拆解首个指标");
                }
                dims.add(key);
            }
        } else {
            if (f != null) {
                for (String key : f.dimensions()) {
                    if (!canDrill(model, scope, metric, List.of(key), filters, excluded)) {
                        throw new BiException(ErrorCode.INVALID_QUERY, "所选维度不适用于该指标");
                    }
                    dims.add(key);
                }
            }
            // 同一层级优先从根开始，已筛选的层级继续向下拆解。
            for (Dimension dim : model.dimensions()) {
                if (dims.size() >= 2) {
                    break;
                }
                String key = dim.key();
                if (dim.parent() != null && !filters.containsKey(dim.parent())) {
                    continue;
                }
                if (filters.containsKey(key) || dims.contains(key)) {
                    continue;
                }
                if (canDrill(model, scope, metric, List.of(key), filters, excluded)) {
                    dims.add(key);
                }
            }
        }
        return dims;
    }

    List<Map<String, String>> choices(QuestionFrame frame, SemanticModel model, Scope scope) {
        String metric = frame.metrics().getFirst();
        return model.dimensions().stream()
                .filter(d ->
                        canDrill(
                                model,
                                scope,
                                metric,
                                List.of(d.key()),
                                frame.filters(),
                                frame.excluded()))
                .map(d -> Map.of("key", d.key(), "name", d.name()))
                .toList();
    }

    private boolean canDrill(
            SemanticModel model,
            Scope scope,
            String key,
            List<String> dims,
            Map<String, List<String>> filters,
            Map<String, List<String>> excluded) {
        var sources = model.datasetsOf(key);
        if (model.metric(key).isEmpty()
                || sources.isEmpty()
                || !SemanticSearch.visible(
                        model, model.metric(key).orElseThrow().domain(), scope)) {
            return false;
        }
        for (String dim : dims) {
            if (sources.stream()
                    .anyMatch(ds ->
                            model.dataset(ds)
                                    .flatMap(dataset -> dataset.fieldForDimension(dim))
                                    .isEmpty())) {
                return false;
            }
        }
        return answerable(
                new QuestionFrame(
                        List.of(key),
                        dims,
                        filters,
                        excluded,
                        List.of(),
                        null,
                        "last_week",
                        null,
                        null,
                        "wow",
                        null,
                        null,
                        false,
                        null,
                        List.of(),
                        Extra.NONE),
                model,
                scope);
    }

    private static List<String> keys(Map<String, Object> options, String key, int max) {
        if (!(options.get(key) instanceof List<?> values)
                || values.size() > max
                || values.stream().anyMatch(v -> !(v instanceof String))) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请检查指标和维度列表");
        }
        return values.stream().map(String::valueOf).distinct().toList();
    }

    private static String defaultCompare(@Nullable QuestionFrame f, String range) {
        if (f != null && f.rolling()) {
            return TimeSpec.POP;
        }
        if (range.contains("month")) {
            return "mom";
        }
        if (range.contains("year") || "ytd".equals(range) || range.contains("quarter")) {
            return "yoy";
        }
        if ("yesterday".equals(range) || "today".equals(range)) {
            return "dod";
        }
        return "wow";
    }

    boolean answerable(QuestionFrame f, SemanticModel model, Scope scope) {
        try {
            queries.compile(f.toQuery(), model, scope);
            return true;
        } catch (BiException e) {
            return false;
        }
    }

    static List<String> dimensions(TaskGraph graph) {
        return graph.nodes().stream()
                .filter(n -> n.tool().equals("dimension_drilldown"))
                .map(n -> (String) n.params().get("dimension"))
                .toList();
    }
}
