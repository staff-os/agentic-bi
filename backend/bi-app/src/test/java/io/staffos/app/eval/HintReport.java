package io.staffos.app.eval;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** 以同一批题号为分母，避免靠少给选项来提高正确率。 */
final class HintReport {
    private HintReport() {}

    record Row(
            HintCases group,
            HintCases.Score base,
            HintCases.Score dictionary,
            HintCases.Score literal,
            HintCases.Score ontology) {}

    static void write(List<Row> rows, Map<String, Long> micros, String config) throws IOException {
        var out =
                new StringBuilder("# 业务词义四组对照\n\n固定日期 2026-12-15，规则引擎与 H2。合成场景，不代表线上正确率。\n\n")
                        .append("题集 SHA-256 `")
                        .append(HintCases.DIGEST)
                        .append("`，补充题摘要 `")
                        .append(HintCases.TRANSFER)
                        .append("`，新表达摘要 `")
                        .append(HintCases.NOVEL)
                        .append("`，定稿后测试摘要 `")
                        .append(HintCases.HOLDOUT)
                        .append("`，词表摘要 `")
                        .append(config)
                        .append("`。\n\n")
                        .append(
                                "开发和保留组各 40 题，另有 15 组补充问法、30 组新表达和 15 组定稿后测试。transfer-oov"
                                    + " 是补充问法中未命中词表的 10"
                                    + " 组，不重复计入总数。每题包含正例、点选及反例。保留组由开发者预先编写，非独立业务盲测。正例直接回答即使正确也不计入整组通过。")
                        .append("反例须继续澄清且不出现禁选指标。违反标注执行包括反例直接执行及正例查询条件错误，含无数据的查询。\n\n");
        for (String split :
                List.of("dev", "reserve", "transfer", "transfer-oov", "novel", "holdout")) {
            var part =
                    rows.stream()
                            .filter(r ->
                                    split.equals("transfer-oov")
                                            ? r.group.transferOov()
                                            : r.group.id().startsWith(split))
                            .toList();
            out.append("## ")
                    .append(split)
                    .append("\n\n")
                    .append(
                            "| 方案 | 前三命中 | 点选正确/实际点选 | 正例无候选 | 正例直答 | 反例误导首选 | 含禁选 | 反例通过 | 违反标注执行"
                                    + " | 整组通过 |\n")
                    .append("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n");
            summary(out, "原版", part.stream().map(Row::base).toList());
            summary(out, "词典", part.stream().map(Row::dictionary).toList());
            summary(out, "词表本体", part.stream().map(Row::literal).toList());
            summary(out, "组合召回", part.stream().map(Row::ontology).toList());
            changes(out, "词表本体", part, r -> r.literal.passed());
            changes(out, "原版", part, r -> r.base.passed());
            changes(out, "词典", part, r -> r.dictionary.passed());
        }
        out.append("\n预热后交错运行，本地建议分支 P95（微秒）")
                .append(micros)
                .append("。\n\n")
                .append(
                        "## 逐组结果\n\n"
                                + "| 编号 | 正例 | 反例 | 原版 | 词典 | 词表本体 | 组合召回 |\n"
                                + "|---|---|---|---|---|---|---|\n");
        for (Row r : rows) {
            out.append(
                    "| %s | %s | %s | %s | %s | %s | %s |%n"
                            .formatted(
                                    r.group.id(),
                                    r.group.positive(),
                                    r.group.negative(),
                                    r.base.detail(),
                                    r.dictionary.detail(),
                                    r.literal.detail(),
                                    r.ontology.detail()));
        }
        var dir = Files.createDirectories(Path.of("target", "question-eval"));
        Files.writeString(dir.resolve("hints.md"), out.toString().replace("\r\n", "\n"));
    }

    private static void changes(
            StringBuilder out, String name, List<Row> part, Predicate<Row> before) {
        long better =
                part.stream().filter(before.negate()).filter(r -> r.ontology.passed()).count();
        long worse = part.stream().filter(before).filter(r -> !r.ontology.passed()).count();
        out.append(
                "\n与%s相比，整组改善 %d，退化 %d，不变 %d。\n"
                        .formatted(name, better, worse, part.size() - better - worse));
    }

    private static void summary(StringBuilder out, String label, List<HintCases.Score> scores) {
        out.append(
                "| %s | %d | %d/%d | %d | %d | %d | %d | %d | %d | %d/%d |%n"
                        .formatted(
                                label,
                                scores.stream().filter(HintCases.Score::top3).count(),
                                scores.stream().filter(HintCases.Score::confirmed).count(),
                                scores.stream().filter(HintCases.Score::clicked).count(),
                                scores.stream().filter(HintCases.Score::noOptions).count(),
                                scores.stream().filter(HintCases.Score::direct).count(),
                                scores.stream().filter(HintCases.Score::misleading).count(),
                                scores.stream().filter(HintCases.Score::forbidden).count(),
                                scores.stream().filter(HintCases.Score::negativeSafe).count(),
                                scores.stream().filter(HintCases.Score::wrong).count(),
                                scores.stream().filter(HintCases.Score::passed).count(),
                                scores.size()));
    }
}
