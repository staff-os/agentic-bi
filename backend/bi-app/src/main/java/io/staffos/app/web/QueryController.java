package io.staffos.app.web;

import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.query.QueryService;
import io.staffos.query.acl.ExportGuard;
import io.staffos.query.compile.CompiledQuery;
import io.staffos.query.gateway.SqlGateway;
import io.staffos.query.result.QueryResult;
import io.staffos.query.result.ResultStore;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Semantic queries (semq/v1), explain, stored results and the SQL gateway. */
@RestController
@RequestMapping("/api/v1")
public class QueryController {
    private final QueryService queries;
    private final SqlGateway gateway;
    private final ExportGuard exports;

    public QueryController(QueryService queries, SqlGateway gateway, ExportGuard exports) {
        this.exports = exports;
        this.queries = queries;
        this.gateway = gateway;
    }

    /**
     * SQL gateway request.
     *
     * @param sql one read-only SELECT
     * @param dataSource data source key
     */
    public record SqlRequest(String sql, String dataSource) {}

    @Audited("query.execute")
    @PostMapping(path = "/query", consumes = MediaType.APPLICATION_JSON_VALUE)
    public QueryResult query(@RequestBody String body) {
        Scope scope = CurrentScope.get();
        QueryResult r = queries.execute(queries.parser().parse(body), scope);
        return Access.canSeeSql(scope) ? r : masked(r);
    }

    @Audited("query.explain")
    @PostMapping(path = "/query/explain", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> explain(@RequestBody String body) {
        Scope scope = CurrentScope.get();
        CompiledQuery c = queries.compile(queries.parser().parse(body), scope);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("columns", c.columns());
        out.put("calibers", c.calibers());
        out.put("datasets", c.datasets());
        out.put("resolvedTime", c.resolvedTime());
        boolean technical = Access.canSeeSql(scope);
        out.put(
                "metrics",
                technical
                        ? c.metricTraces()
                        : c.metricTraces().stream().map(m -> m.business()).toList());
        out.put(
                "fields",
                technical
                        ? c.fieldTraces()
                        : c.fieldTraces().stream().map(f -> f.business()).toList());
        out.put("rowFilters", c.rowFilters());
        out.put("maskedFields", c.maskedFields());
        out.put("warnings", c.warnings());
        out.put("fingerprint", c.fingerprint());
        if (Access.canSeeSql(scope)) {
            out.put("sql", c.sql());
            out.put("params", c.params().stream().map(String::valueOf).toList());
        }
        return out;
    }

    @Audited("result.read")
    @GetMapping("/results/{id}")
    public ResultStore.Stored result(@PathVariable String id) {
        ResultStore.Stored s = queries.stored(id, CurrentScope.get());
        // 整份结果可以直接保存，按导出处理
        exports.check(s.lineage(), CurrentScope.get());
        return s;
    }

    @Audited("result.download")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                    @io.swagger.v3.oas.annotations.media.Content(
                            mediaType = "text/csv",
                            schema = @io.swagger.v3.oas.annotations.media.Schema(type = "string")))
    @GetMapping(path = "/results/{id}/csv", produces = "text/csv")
    public void csv(@PathVariable String id, jakarta.servlet.http.HttpServletResponse response)
            throws java.io.IOException {
        ResultStore.Stored s = queries.stored(id, CurrentScope.get());
        exports.check(s.lineage(), CurrentScope.get());
        List<String> cols = s.rows().isEmpty() ? List.of() : List.copyOf(s.rows().get(0).keySet());
        response.setCharacterEncoding(java.nio.charset.StandardCharsets.UTF_8.name());
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=\"" + id + ".csv\"");
        var w = new java.io.BufferedWriter(response.getWriter());
        w.write(cols.stream().map(QueryController::header).collect(Collectors.joining(",")));
        w.write('\n');
        for (Map<String, Object> row : s.rows()) {
            for (int i = 0; i < cols.size(); i++) {
                if (i > 0) {
                    w.write(',');
                }
                w.write(cell(row.get(cols.get(i))));
            }
            w.write('\n');
        }
        w.flush();
    }

    @Audited("sql.execute")
    @PostMapping("/sql")
    public SqlGateway.GatewayResult sql(@RequestBody SqlRequest req) {
        Scope scope = CurrentScope.get();
        Access.requireSql(scope);
        return gateway.execute(req.sql(), req.dataSource(), scope);
    }

    /** 计算列的表头是用户填写的名称，避免被电子表格当作公式执行。 */
    private static String header(String name) {
        return cell(!name.isEmpty() && "=+-@".indexOf(name.charAt(0)) >= 0 ? "'" + name : name);
    }

    private static String cell(Object v) {
        String s = v == null ? "" : String.valueOf(v);
        return s.contains(",") || s.contains("\"") || s.contains("\n")
                ? "\"" + s.replace("\"", "\"\"") + "\""
                : s;
    }

    static QueryResult masked(QueryResult r) {
        return new QueryResult(
                r.status(),
                r.columns(),
                r.rows(),
                r.total(),
                r.rowCount(),
                r.truncated(),
                r.resultId(),
                r.lineage().withoutSqlParams(),
                r.warnings(),
                r.cached(),
                "",
                r.freshness(),
                r.quality(),
                r.executedAt());
    }
}
