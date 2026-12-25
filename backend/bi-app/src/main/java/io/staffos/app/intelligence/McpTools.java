package io.staffos.app.intelligence;

import io.staffos.agent.AgentService;
import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 外部工具沿用登录身份和语义编译器。归因只能提交计划，确认仍由工作台完成。 */
@Service
public class McpTools {
    private static final Map<String, String> STRING = Map.of("type", "string");
    private static final List<Map<String, Object>> TOOLS =
            List.of(
                    tool("metric_catalog", "列出可查询指标，或按业务词搜索。", Map.of("q", STRING)),
                    tool("metric_graph", "查找指标依赖、数据集和可分组维度。", Map.of("metric", STRING), "metric"),
                    tool(
                            "semantic_query",
                            "执行语义查询协议（SemQ，semq/v1）查询，返回有权查看的预览行。禁止 SQL。",
                            Map.of(
                                    "query",
                                    Map.of(
                                            "type",
                                            "object",
                                            "properties",
                                            Map.of(
                                                    "version",
                                                    Map.of("const", "semq/v1"),
                                                    "metrics",
                                                    Map.of("type", "array", "items", STRING)),
                                            "required",
                                            List.of("version", "metrics"))),
                            "query"),
                    tool(
                            "series_insights",
                            "时序预测、异常识别和均值差置换检验。",
                            Map.of(
                                    "metric",
                                    STRING,
                                    "grain",
                                    Map.of(
                                            "type",
                                            "string",
                                            "enum",
                                            List.of("day", "week", "month")),
                                    "history",
                                    Map.of("type", "integer", "minimum", 8, "maximum", 180),
                                    "horizon",
                                    Map.of("type", "integer", "minimum", 1, "maximum", 12)),
                            "metric",
                            "grain",
                            "history",
                            "horizon"),
                    tool(
                            "plan_attribution",
                            "创建待确认归因计划，如为什么上周华东GMV下滑了。由用户在 BI 工作台确认。",
                            Map.of("question", STRING),
                            "question"),
                    tool(
                            "attribution_result",
                            "读取自己在工作台确认的归因计划状态和审查通过的结论。",
                            Map.of("sessionId", STRING, "planId", STRING),
                            "sessionId",
                            "planId"));

    private final SemanticRepository models;
    private final Discovery discovery;
    private final QueryService queries;
    private final SeriesService series;
    private final AgentService agent;
    private final SessionEventStore events;
    private final JsonMapper json;

    public McpTools(
            SemanticRepository models,
            Discovery discovery,
            QueryService queries,
            SeriesService series,
            AgentService agent,
            SessionEventStore events,
            JsonMapper json) {
        this.models = models;
        this.discovery = discovery;
        this.queries = queries;
        this.series = series;
        this.agent = agent;
        this.events = events;
        this.json = json;
    }

    private static Map<String, Object> tool(
            String name, String description, Map<String, Object> properties, String... required) {
        return Map.of(
                "name",
                name,
                "description",
                description,
                "inputSchema",
                Map.of(
                        "type",
                        "object",
                        "properties",
                        properties,
                        "required",
                        List.of(required),
                        "additionalProperties",
                        false));
    }

    public List<Map<String, Object>> list() {
        return TOOLS;
    }

    public Object call(String name, JsonNode args, Scope scope) {
        if (!args.isObject()) {
            throw new IllegalArgumentException("工具参数必须是对象");
        }
        var tool =
                list().stream()
                        .filter(t -> t.get("name").equals(name))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("工具不存在"));
        var schema = json.valueToTree(tool.get("inputSchema"));
        for (var field : args.properties()) {
            if (!schema.path("properties").has(field.getKey())) {
                throw new IllegalArgumentException("不支持该参数");
            }
        }
        return switch (name) {
            case "metric_catalog" -> catalog(args, scope);
            case "metric_graph" -> discovery.neighborhood(scope, text(args, "metric"), 2);
            case "semantic_query" -> query(args.path("query"), scope);
            case "series_insights" ->
                    series.run(
                            new SeriesService.SeriesRequest(
                                    text(args, "metric"),
                                    text(args, "grain"),
                                    integer(args, "history"),
                                    integer(args, "horizon"),
                                    List.of()),
                            scope);
            case "plan_attribution" -> propose(text(args, "question"), scope);
            case "attribution_result" ->
                    report(text(args, "sessionId"), text(args, "planId"), scope);
            default -> throw new IllegalArgumentException("工具不存在");
        };
    }

    private static String text(JsonNode args, String key) {
        var node = args.path(key);
        if (!node.isString() || node.asString().isBlank() || node.asString().length() > 500) {
            throw new IllegalArgumentException("请检查参数 " + key);
        }
        return node.asString();
    }

    private static int integer(JsonNode args, String key) {
        if (!args.path(key).isInt()) {
            throw new IllegalArgumentException("需要整数参数 " + key);
        }
        return args.path(key).asInt();
    }

    private Object catalog(JsonNode args, Scope scope) {
        if (args.has("q")) {
            return discovery.search(scope, text(args, "q"));
        }
        var model = models.current(scope);
        return Map.of(
                "items",
                model.metrics().stream()
                        .filter(m -> SemanticSearch.queryable(model, m, scope))
                        .map(m ->
                                Map.of(
                                        "key",
                                        m.key(),
                                        "name",
                                        m.name(),
                                        "unit",
                                        String.valueOf(m.unit()),
                                        "synonyms",
                                        m.synonyms()))
                        .toList());
    }

    private Object query(JsonNode input, Scope scope) {
        if (!input.isObject()
                || !input.path("metrics").isArray()
                || input.path("metrics").size() > 10) {
            throw new IllegalArgumentException("请提供语义查询协议（SemQ，semq/v1）查询对象和 1 至 10 个指标");
        }
        var model = models.current(scope);
        for (var m : input.path("metrics")) {
            if (!m.isString()
                    || model.metric(m.asString())
                            .filter(x -> SemanticSearch.queryable(model, x, scope))
                            .isEmpty()) {
                throw new BiException(ErrorCode.PERMISSION_DENIED, "请选择目录中的可用指标");
            }
        }
        var q = queries.parser().parse(input);
        var r = queries.execute(q, scope);
        return Map.of(
                "columns",
                r.columns(),
                "rows",
                r.rows(),
                "rowCount",
                r.rowCount(),
                "truncated",
                r.truncated() || r.rows().size() < r.rowCount(),
                "warnings",
                r.warnings());
    }

    private Object propose(String question, Scope scope) {
        if (!agent.isAttribution(question)) {
            throw new IllegalArgumentException("请使用含有为什么或归因的分析问题");
        }
        var session =
                agent.createSession(
                        scope, "MCP · " + question.substring(0, Math.min(60, question.length())));
        agent.proposeAttribution(session.id(), question, scope);
        for (var event : events.after(session.id(), 0)) {
            if (EventType.PLAN_PROPOSED.equals(event.type())
                    && Boolean.TRUE.equals(event.payload().get("requiresConfirmation"))) {
                return Map.of(
                        "status",
                        "awaiting_confirmation",
                        "sessionId",
                        session.id(),
                        "title",
                        session.title(),
                        "planId",
                        event.payload().get("planId"),
                        "description",
                        event.payload().get("description"));
            }
        }
        throw new BiException(ErrorCode.INVALID_QUERY, "未生成计划，请在工作台检查问题并补充指标");
    }

    private Object report(String sessionId, String planId, Scope scope) {
        agent.session(sessionId, scope);
        List<SessionEvent> log =
                events.after(sessionId, 0).stream()
                        .filter(e -> planId.equals(e.payload().get("planId")))
                        .toList();
        if (log.stream().noneMatch(e -> EventType.PLAN_PROPOSED.equals(e.type()))) {
            throw new BiException(ErrorCode.NOT_FOUND, "没有找到对应计划");
        }
        int confirmed = -1;
        for (int i = 0; i < log.size(); i++) {
            if (EventType.PLAN_CONFIRMED.equals(log.get(i).type())) {
                confirmed = i;
            }
        }
        if (confirmed < 0) {
            return Map.of("status", "awaiting_confirmation");
        }
        var run = log.subList(confirmed, log.size());
        if (!EventType.TURN_DONE.equals(run.getLast().type())) {
            return Map.of("status", "running");
        }
        var report = run.stream().filter(e -> EventType.REPORT.equals(e.type())).findFirst();
        if (report.isEmpty()) {
            return Map.of("status", "no_report");
        }
        var data = json.valueToTree(report.get().payload());
        if (!scope.permissionFingerprint().equals(data.path("accessVersion").asString(""))
                || models.current(scope).version() != data.path("modelVersion").asLong(-1)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "访问范围或口径已变化，请重新分析");
        }
        var review =
                run.stream()
                        .filter(e -> EventType.REVIEW.equals(e.type()))
                        .findFirst()
                        .orElseThrow();
        var verdict = json.valueToTree(review.payload()).path("review");
        if (!"PASS".equals(verdict.path("verdict").asString(""))) {
            return Map.of("status", "withheld");
        }
        return Map.of(
                "status",
                "complete",
                "conclusion",
                data.at("/report/conclusion"),
                "checkedFigures",
                verdict.path("checkedFigures"));
    }
}
