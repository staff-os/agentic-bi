package io.staffos.app.web;

import io.staffos.analysis.AnalysisFields.FieldPanel;
import io.staffos.analysis.AnalysisLayout;
import io.staffos.analysis.AnalysisService;
import io.staffos.analysis.AnalysisService.AnalysisRun;
import io.staffos.analysis.AnalysisService.AnalysisSummary;
import io.staffos.analysis.AnalysisService.OpenedAnalysis;
import io.staffos.analysis.AnalysisService.SaveAnalysis;
import io.staffos.analysis.LayoutQueries.FromQuery;
import io.staffos.common.Scope;
import io.staffos.dashboard.XlsxWriter;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.query.QueryService;
import io.staffos.query.acl.ExportGuard;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.result.QueryResult;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Self-service analysis: the field panel, running a layout, opening an answer's query in the
 * workbench, exporting, and saved analyses.
 */
@RestController
@RequestMapping("/api/v1")
public class AnalysisController {
    static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private final AnalysisService analyses;
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private final QueryService queries;
    private final ExportGuard exports;
    private final Clock clock;

    public AnalysisController(
            AnalysisService analyses, QueryService queries, ExportGuard exports, Clock clock) {
        this.exports = exports;
        this.clock = clock;
        this.analyses = analyses;
        this.queries = queries;
    }

    /**
     * Sharing switched.
     *
     * @param shared share with the tenant
     */
    public record AnalysisSharing(boolean shared) {}

    // ------------------------------------------------------------------ the workbench

    @GetMapping("/analysis/fields")
    public FieldPanel analysisFields() {
        return analyses.fields(CurrentScope.get());
    }

    @Audited("analysis.run")
    @PostMapping("/analysis/run")
    public AnalysisRun runAnalysis(@RequestBody AnalysisLayout layout) {
        Scope scope = CurrentScope.get();
        AnalysisRun run = analyses.run(layout, scope);
        return Access.canSeeSql(scope)
                ? run
                : new AnalysisRun(
                        run.query(), QueryController.masked(run.result()), run.summaries());
    }

    @PostMapping(path = "/analysis/from-query", consumes = MediaType.APPLICATION_JSON_VALUE)
    public FromQuery analysisFromQuery(@RequestBody String query) {
        return analyses.fromQuery(queries.parser().parse(query), CurrentScope.get());
    }

    @GetMapping("/analysis/dimensions/{key}/values")
    public List<String> analysisValues(@PathVariable String key) {
        return analyses.values(key, CurrentScope.get());
    }

    @Audited("result.download")
    @PostMapping("/analysis/export")
    public ResponseEntity<byte[]> exportAnalysis(
            @RequestBody AnalysisLayout layout,
            @RequestParam(defaultValue = "xlsx") String format,
            @RequestParam(defaultValue = "分析") String title) {
        Scope scope = CurrentScope.get();
        exports.require(scope);
        QueryResult r = analyses.run(layout, scope).result();
        exports.check(r.lineage(), scope);
        List<List<@Nullable Object>> table = table(r);
        List<String> sheets = XlsxWriter.names(List.of(title, "导出说明"));
        boolean csv = "csv".equals(format);
        byte[] content =
                csv
                        ? csv(table).getBytes(StandardCharsets.UTF_8)
                        : XlsxWriter.write(
                                List.of(
                                        new XlsxWriter.Sheet(sheets.get(0), table),
                                        new XlsxWriter.Sheet(
                                                sheets.get(1), notes(title, r, scope))));
        String name = title.replaceAll("[\\\\/:*?\"<>|]", "_") + (csv ? ".csv" : ".xlsx");
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(csv ? "text/csv;charset=UTF-8" : XLSX))
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(name, StandardCharsets.UTF_8)
                                .build()
                                .toString())
                .body(content);
    }

    /** 导出人、时间和数据来源，随文件一起流转，便于追溯。 */
    private List<List<@Nullable Object>> notes(String title, QueryResult r, Scope scope) {
        var datasets = r.lineage().metrics().stream().map(m -> m.datasetName()).distinct();
        return List.of(
                List.of("分析", title),
                List.of("导出人", scope.userId()),
                List.of("导出时间", MINUTE.format(ZonedDateTime.now(clock))),
                List.of("数据集", datasets.filter(n -> !n.isBlank()).collect(Collectors.joining("、"))),
                List.of("口径", String.join("、", r.lineage().calibers())),
                List.of("数据按导出人的权限计算，脱敏字段保持脱敏。"));
    }

    /** Header labels with units, the rows, then the total row when there is one. */
    static List<List<@Nullable Object>> table(QueryResult r) {
        List<List<@Nullable Object>> out = new ArrayList<>();
        List<OutputColumn> cols = r.columns();
        List<@Nullable Object> header = new ArrayList<>();
        for (OutputColumn c : cols) {
            String unit = c.unit();
            header.add(unit == null || unit.isBlank() ? c.label() : c.label() + "（" + unit + "）");
        }
        out.add(header);
        for (Map<String, Object> row : r.rows()) {
            out.add(line(cols, row, null));
        }
        Map<String, Object> total = r.total();
        if (total != null) {
            out.add(line(cols, total, "合计"));
        }
        return out;
    }

    private static List<@Nullable Object> line(
            List<OutputColumn> cols, Map<String, Object> row, @Nullable String first) {
        List<@Nullable Object> line = new ArrayList<>();
        for (int i = 0; i < cols.size(); i++) {
            Object v = row.get(cols.get(i).name());
            line.add(i == 0 && first != null && v == null ? first : v);
        }
        return line;
    }

    private static String csv(List<List<@Nullable Object>> table) {
        StringBuilder sb = new StringBuilder("﻿");
        for (List<@Nullable Object> line : table) {
            sb.append(line.stream().map(AnalysisController::cell).collect(Collectors.joining(",")))
                    .append('\n');
        }
        return sb.toString();
    }

    private static String cell(@Nullable Object v) {
        String s = v == null ? "" : String.valueOf(v);
        if (!s.isEmpty() && "=+-@".indexOf(s.charAt(0)) >= 0 && !(v instanceof Number)) {
            s = "'" + s;
        }
        return s.contains(",") || s.contains("\"") || s.contains("\n")
                ? "\"" + s.replace("\"", "\"\"") + "\""
                : s;
    }

    // ------------------------------------------------------------------ saved analyses

    @GetMapping("/analyses")
    public List<AnalysisSummary> listAnalyses(@RequestParam(defaultValue = "mine") String scope) {
        return analyses.list(CurrentScope.get(), "shared".equals(scope));
    }

    @GetMapping("/analyses/{id}")
    public OpenedAnalysis openAnalysis(@PathVariable String id) {
        return analyses.open(id, CurrentScope.get());
    }

    @Audited("analysis.create")
    @PostMapping("/analyses")
    public ResponseEntity<OpenedAnalysis> createAnalysis(@RequestBody SaveAnalysis body) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(analyses.create(CurrentScope.get(), body));
    }

    @Audited("analysis.update")
    @PutMapping("/analyses/{id}")
    public OpenedAnalysis updateAnalysis(@PathVariable String id, @RequestBody SaveAnalysis body) {
        return analyses.update(CurrentScope.get(), id, body);
    }

    @Audited("analysis.share")
    @PutMapping("/analyses/{id}/sharing")
    public OpenedAnalysis shareAnalysis(
            @PathVariable String id, @RequestBody AnalysisSharing body) {
        return analyses.share(CurrentScope.get(), id, body.shared());
    }

    @Audited("analysis.delete")
    @DeleteMapping("/analyses/{id}")
    public ResponseEntity<Void> deleteAnalysis(@PathVariable String id) {
        analyses.delete(CurrentScope.get(), id);
        return ResponseEntity.noContent().build();
    }
}
