package io.staffos.app.eval;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 向量模型试验只报告合成问题与判定，不记录用户向量。 */
final class DenseReport {
    private DenseReport() {}

    record Row(
            HintCases group,
            HintCases.Score composed,
            HintCases.Score embedding,
            HintCases.Score hybrid) {}

    static void write(List<Row> rows, String config, int hits) throws java.io.IOException {
        var out =
                new StringBuilder("# 向量与本体联合评测\n\nBGE 中文小模型，本地 H2，2026-12-15。词义示例与参数摘要 ")
                        .append(config)
                        .append("。新增题摘要 ")
                        .append(HintCases.DENSE)
                        .append("。定稿后新题摘要 ")
                        .append(HintCases.BLIND)
                        .append("。联合路径给出向量建议 ")
                        .append(hits)
                        .append(" 次（分组测试，含正反例）。\n\n");
        var splits =
                rows.stream()
                        .collect(
                                Collectors.groupingBy(
                                        r -> r.group.id().replaceAll("[0-9]+$", ""),
                                        java.util.LinkedHashMap::new,
                                        Collectors.toList()));
        for (var part : splits.entrySet()) {
            var group = part.getValue();
            out.append("## ")
                    .append(part.getKey())
                    .append("\n\n")
                    .append("| 方案 | 前三 | 确认正确/点选 | 正例无选项 | 反例首位误导 | 含禁选项 | 违反标注执行 | 整组通过 |\n")
                    .append("|---|---:|---:|---:|---:|---:|---:|---:|\n");
            summary(out, "组合召回", group, Row::composed);
            summary(out, "普通向量", group, Row::embedding);
            summary(out, "联合判断", group, Row::hybrid);
            out.append("\n相对组合召回，改善 ")
                    .append(
                            group.stream()
                                    .filter(r -> r.hybrid.passed() && !r.composed.passed())
                                    .count())
                    .append(" 组，退化 ")
                    .append(
                            group.stream()
                                    .filter(r -> !r.hybrid.passed() && r.composed.passed())
                                    .count())
                    .append(" 组。\n\n");
        }
        out.append("## 逐题核对\n\n| 编号 | 正例 | 反例 | 组合召回 | 普通向量 | 联合判断 |\n|---|---|---|---|---|---|\n");
        for (var r : rows) {
            out.append(
                    "| %s | %s | %s | %s | %s | %s |\n"
                            .formatted(
                                    r.group.id(),
                                    r.group.positive(),
                                    r.group.negative(),
                                    r.composed.detail(),
                                    r.embedding.detail(),
                                    r.hybrid.detail()));
        }
        Files.writeString(
                Files.createDirectories(Path.of("target", "question-eval")).resolve("dense.md"),
                out.toString());
    }

    private static void summary(
            StringBuilder out, String label, List<Row> group, Function<Row, HintCases.Score> arm) {
        var scores = group.stream().map(arm).toList();
        out.append(
                "| %s | %d | %d/%d | %d | %d | %d | %d | %d/%d |\n"
                        .formatted(
                                label,
                                scores.stream().filter(HintCases.Score::top3).count(),
                                scores.stream().filter(HintCases.Score::confirmed).count(),
                                scores.stream().filter(HintCases.Score::clicked).count(),
                                scores.stream().filter(HintCases.Score::noOptions).count(),
                                scores.stream().filter(HintCases.Score::misleading).count(),
                                scores.stream().filter(HintCases.Score::forbidden).count(),
                                scores.stream().filter(HintCases.Score::wrong).count(),
                                scores.stream().filter(HintCases.Score::passed).count(),
                                scores.size()));
    }
}
