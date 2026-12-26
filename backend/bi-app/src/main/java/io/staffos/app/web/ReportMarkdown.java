package io.staffos.app.web;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** Writes an analysis report as Markdown: what it found, over which dates, calibers and data. */
final class ReportMarkdown {
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Map<String, String> COMPARE =
            Map.of("dod", "日环比", "wow", "周环比", "mom", "月环比", "yoy", "同比", "pop", "环比");
    private static final Map<String, String> SOURCE =
            Map.of("DEFAULT", "默认口径", "PERSONAL", "个人口径", "EXPLICIT", "指定口径");
    private static final Map<String, String> LEVEL = Map.of("HIGH", "高", "MEDIUM", "中", "LOW", "低");

    /**
     * One step of the plan that ran.
     *
     * @param title what it did
     * @param summary what it found; null when it did not finish
     */
    record Step(String title, @Nullable String summary) {}

    /**
     * What a report file is written from.
     *
     * @param question the question it answers
     * @param at when it was written
     * @param by 下载人
     * @param downloadedAt 下载时间
     * @param payload the report event's payload
     * @param review the review of it; a missing node when there is none
     * @param steps the plan's steps in the order they ran
     */
    record Source(
            String question,
            Instant at,
            String by,
            Instant downloadedAt,
            JsonNode payload,
            JsonNode review,
            List<Step> steps) {}

    private final StringBuilder out = new StringBuilder();

    private ReportMarkdown() {}

    /** The file's text. SQL is only written when asked for. */
    static String write(Source s, ZoneId zone, boolean withSql) {
        ReportMarkdown m = new ReportMarkdown();
        JsonNode report = s.payload().path("report");
        JsonNode queries = s.payload().path("stepLineages");
        m.line("# " + text(report.path("title")));
        m.line("");
        if (!s.question().isBlank()) {
            m.line("- 提问：" + escape(s.question()));
        }
        m.line("- 生成时间：" + MINUTE.format(s.at().atZone(zone)));
        m.line("- 下载：" + escape(s.by()) + "，" + MINUTE.format(s.downloadedAt().atZone(zone)));
        m.review(s.review());
        var quality = s.payload().path("quality");
        if (quality.isObject() && !"UNCHECKED".equals(quality.path("outcome").asString(""))) {
            String status =
                    switch (quality.path("outcome").asString("")) {
                        case "FAIL" -> "检查未通过";
                        case "PASS" -> "已检查项目通过";
                        default -> "无法核实";
                    };
            m.line(
                    "- 数据质量："
                            + status
                            + ("FULL".equals(quality.path("coverage").asString(""))
                                    ? ""
                                    : "（未覆盖全部范围）"));
        }
        if (s.payload().path("evidenceUnavailable").asBoolean(false)) {
            m.line("- 未保存核对依据");
        }
        m.section("结论");
        m.line(paragraph(report.path("conclusion").asString("")));
        m.claims(report.path("claims"));
        m.section("时间范围");
        m.periods(queries);
        m.filters(queries);
        m.section("指标口径");
        m.calibers(queries);
        m.section("数据来源");
        m.sources(queries);
        m.access(queries);
        m.steps(s.steps());
        if (withSql) {
            m.sql(queries);
        }
        return m.out.toString();
    }

    private void line(String s) {
        out.append(s).append('\n');
    }

    private void section(String title) {
        line("");
        line("## " + title);
        line("");
    }

    /** The lines, or a note that the report did not record any. */
    private void bullets(Iterable<String> lines) {
        boolean any = false;
        for (String l : lines) {
            line("- " + l);
            any = true;
        }
        if (!any) {
            line("未记录。");
        }
    }

    private void review(JsonNode review) {
        if (!review.isObject()) {
            line("- 审查：未审查");
            return;
        }
        boolean pass = "PASS".equals(review.path("verdict").asString(""));
        String level = review.path("credibility").asString("");
        line(
                "- 审查："
                        + (pass ? "通过" : "未通过")
                        + "，可信度"
                        + LEVEL.getOrDefault(level, "低")
                        + "，核对数字 "
                        + review.path("checkedFigures").asInt(0)
                        + " 处");
        for (JsonNode issue : review.path("issues")) {
            line("  - 待复核：" + text(issue.path("problem")));
        }
    }

    private void claims(JsonNode claims) {
        if (claims.isEmpty()) {
            return;
        }
        section("证据");
        int i = 1;
        for (JsonNode c : claims) {
            boolean inferred = "INFERENCE".equals(c.path("kind").asString(""));
            line(i++ + ". " + (inferred ? "（推断）" : "") + text(c.path("text")));
        }
    }

    private void periods(JsonNode queries) {
        // 各步骤的取数时间可能不同，相同的合并，不同的分别列出并注明步骤。
        Map<String, List<String>> byPeriod = new LinkedHashMap<>();
        for (JsonNode q : queries) {
            JsonNode t = q.path("lineage").path("resolvedTime");
            if (!t.isObject()) {
                continue;
            }
            StringBuilder p = new StringBuilder(range(t));
            for (Map.Entry<String, JsonNode> c : t.path("compare").properties()) {
                p.append("；")
                        .append(COMPARE.getOrDefault(c.getKey(), escape(c.getKey())))
                        .append("对比期 ")
                        .append(range(c.getValue()));
            }
            byPeriod.computeIfAbsent(p.toString(), k -> new ArrayList<>())
                    .add(text(q.path("title")));
        }
        List<String> lines = new ArrayList<>();
        byPeriod.forEach((period, titles) ->
                lines.add(
                        byPeriod.size() == 1
                                ? period
                                : period + "（" + String.join("、", titles) + "）"));
        bullets(lines);
    }

    private static String range(JsonNode period) {
        return text(period.path("start")) + " 至 " + text(period.path("end"));
    }

    /** What the question limited the numbers to, e.g. 大区 = 华东. */
    private void filters(JsonNode queries) {
        Set<String> lines = new LinkedHashSet<>();
        for (JsonNode q : queries) {
            for (JsonNode f : q.path("lineage").path("fields")) {
                if ("QUERY_FILTER".equals(f.path("role").asString(""))) {
                    String rule = f.path("rule").asString("").replace("（本次提问过滤）", "");
                    lines.add(text(f.path("fieldName")) + " " + escape(rule));
                }
            }
        }
        if (!lines.isEmpty()) {
            section("筛选条件");
            bullets(lines);
        }
    }

    private void calibers(JsonNode queries) {
        Set<String> lines = new LinkedHashSet<>();
        for (JsonNode q : queries) {
            JsonNode lineage = q.path("lineage");
            if (lineage.path("unverified").asBoolean(false)) {
                lines.add("「" + text(q.path("title")) + "」直接查询数据表，未经指标口径校验");
            }
            for (JsonNode m : lineage.path("metrics")) {
                String source = m.path("source").asString("");
                lines.add(
                        text(m.path("name"))
                                + "（v"
                                + m.path("version").asInt(0)
                                + "，"
                                + SOURCE.getOrDefault(source, escape(source))
                                + "）："
                                + text(m.path("summary")));
            }
        }
        bullets(lines);
    }

    private void sources(JsonNode queries) {
        Map<String, String> names = new LinkedHashMap<>();
        Map<String, String> asOf = new LinkedHashMap<>();
        for (JsonNode q : queries) {
            JsonNode lineage = q.path("lineage");
            for (JsonNode d : lineage.path("datasets")) {
                names.putIfAbsent(d.asString(""), text(d));
            }
            for (JsonNode m : lineage.path("metrics")) {
                name(names, m.path("dataset"), m.path("datasetName"));
            }
            for (JsonNode f : q.path("freshness")) {
                name(names, f.path("dataset"), f.path("name"));
                String hour = f.path("latestAt").asString("");
                String latest =
                        hour.length() < 16
                                ? f.path("latest").asString("")
                                : hour.substring(0, 16).replace('T', ' ');
                if (!latest.isEmpty()) {
                    boolean late = "LATE".equals(f.path("status").asString(""));
                    asOf.put(
                            f.path("dataset").asString(""),
                            "，数据截至 " + escape(latest) + (late ? "（延迟）" : ""));
                }
            }
        }
        bullets(
                names.entrySet().stream()
                        .map(e -> e.getValue() + asOf.getOrDefault(e.getKey(), ""))
                        .toList());
    }

    private static void name(Map<String, String> names, JsonNode key, JsonNode name) {
        if (!key.asString("").isEmpty() && !name.asString("").isEmpty()) {
            names.put(key.asString(""), text(name));
        }
    }

    private void access(JsonNode queries) {
        Set<String> lines = new LinkedHashSet<>();
        for (JsonNode q : queries) {
            for (JsonNode r : q.path("lineage").path("rowFilters")) {
                lines.add("行级权限：" + text(r));
            }
            for (JsonNode f : q.path("lineage").path("maskedFields")) {
                lines.add("脱敏字段：" + text(f));
            }
        }
        if (!lines.isEmpty()) {
            section("数据权限");
            line("以上数字只包含提问人有权查看的数据。");
            line("");
            bullets(lines);
        }
    }

    private void steps(List<Step> steps) {
        if (steps.isEmpty()) {
            return;
        }
        section("分析步骤");
        int i = 1;
        for (Step s : steps) {
            String summary = s.summary();
            line(
                    i++
                            + ". "
                            + escape(s.title())
                            + (summary == null
                                    ? "（未完成）"
                                    : summary.isBlank() ? "" : "：" + escape(summary)));
        }
    }

    private void sql(JsonNode queries) {
        boolean first = true;
        for (JsonNode q : queries) {
            String sql = q.path("sql").asString("");
            if (sql.isBlank()) {
                continue;
            }
            if (first) {
                section("执行 SQL");
                first = false;
            }
            String fence = "```";
            while (sql.contains(fence)) {
                fence += "`";
            }
            line("### " + text(q.path("title")));
            line("");
            line(fence + "sql");
            line(sql.strip());
            line(fence);
            List<String> params = new ArrayList<>();
            q.path("lineage").path("sqlParams").forEach(p -> params.add(text(p)));
            if (!params.isEmpty()) {
                line("");
                line("参数：" + String.join("、", params));
            }
            line("");
        }
    }

    private static String text(JsonNode n) {
        return escape(n.asString(""));
    }

    /** One line of plain text: Markdown and HTML in names or model output stay literal. */
    static String escape(String s) {
        return s.strip().replaceAll("\\s*\\R\\s*", " ").replaceAll("([\\\\`*\\[\\]<])", "\\\\$1");
    }

    /** Plain text that starts a line, where a leading mark would open a heading, quote or list. */
    private static String paragraph(String s) {
        return escape(s).replaceFirst("^([#>+-])", "\\\\$1");
    }
}
