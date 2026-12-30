package io.staffos.app.eval;

import io.staffos.semantic.model.SemanticModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Five-layer progressive evaluation diagnosis (10/20/20/40/10) with four-cause failure attribution.
 *
 * <p>Augments {@link Scorer} without changing any existing evaluation gate or frozen question
 * expectation. Produces {@code <id>-diagnosis.md} and {@code <id>-diagnosis.json} under {@code
 * target/question-eval}.
 */
final class EvaluationDiagnosis {

    static final int WEIGHT_PROTOCOL_AND_COMPILE = 10;
    static final int WEIGHT_DATASET_SELECTION = 20;
    static final int WEIGHT_METRIC_AND_FIELD = 20;
    static final int WEIGHT_BUSINESS_RULE = 40;
    static final int WEIGHT_DATA_RESULT = 10;

    private EvaluationDiagnosis() {}

    enum FailureCause {
        NONE,
        ONTOLOGY_GAP,
        RECALL_GAP,
        MODEL_MISUSE,
        IMPLICIT_REQUIREMENT
    }

    record LayerScores(
            int protocolAndCompile,
            int datasetSelection,
            int metricAndField,
            int businessRule,
            int dataResult) {
        int total() {
            return protocolAndCompile
                    + datasetSelection
                    + metricAndField
                    + businessRule
                    + dataResult;
        }
    }

    record QuestionDiagnosis(
            String questionId,
            String group,
            Scorer.Outcome outcome,
            LayerScores scores,
            FailureCause primaryCause,
            List<String> failedChecks,
            String detail) {}

    record RunSnapshot(
            String reportId,
            String modelVersion,
            String hintReleaseVersion,
            String configDigest,
            int totalQuestions,
            double averageTotalScore,
            Map<String, Double> averageLayerScores,
            Map<FailureCause, Long> causeDistribution,
            List<QuestionDiagnosis> failures) {}

    private static final List<String> METRIC_FIELD_TOKENS = List.of("指标", "分组", "粒度");
    private static final List<String> RULE_TOKENS =
            List.of("筛选", "排除", "时间", "对比", "排名", "阈值", "计算", "日期类型", "去年同期");
    private static final List<String> DATA_TOKENS = List.of("不可见内容", "范围外", "结果为空");
    private static final List<String> CLARIFY_TOKENS = List.of("提示", "应进入", "应先澄清", "应说明");

    /** Evaluates one question's five-layer scores and failure cause. */
    static QuestionDiagnosis diagnose(
            Question question,
            String eventType,
            JsonNode payload,
            Scorer.Verdict verdict,
            SemanticModel model) {
        if (verdict.outcome() == Scorer.Outcome.CORRECT) {
            var independent = new ArrayList<String>();
            var scores =
                    new LayerScores(
                            WEIGHT_PROTOCOL_AND_COMPILE,
                            WEIGHT_DATASET_SELECTION,
                            WEIGHT_METRIC_AND_FIELD,
                            WEIGHT_BUSINESS_RULE,
                            WEIGHT_DATA_RESULT);
            if (question.answer() != null
                    && "answer".equals(eventType)
                    && payload.path("result").path("lineage").path("datasets").isArray()) {
                // 原判正确也要独立核对实际绑定，差异单列而不改写冻结期望。
                scores =
                        scoreAnswer(
                                WEIGHT_PROTOCOL_AND_COMPILE,
                                question.answer(),
                                eventType,
                                payload,
                                "",
                                model,
                                independent);
            }
            return new QuestionDiagnosis(
                    question.id(),
                    question.group(),
                    verdict.outcome(),
                    scores,
                    FailureCause.NONE,
                    List.copyOf(independent),
                    "");
        }

        List<String> failed = new ArrayList<>();
        String why = verdict.why() == null ? "" : verdict.why();
        int l1 = "error".equals(eventType) ? 0 : WEIGHT_PROTOCOL_AND_COMPILE;
        if (l1 == 0) {
            failed.add("L1:protocol_or_compile_error");
        }
        LayerScores scores =
                question.answer() != null
                        ? scoreAnswer(l1, question.answer(), eventType, payload, why, model, failed)
                        : scoreNonAnswer(l1, verdict, why, failed);

        FailureCause cause = attributeCause(question, eventType, payload, verdict, model);
        return new QuestionDiagnosis(
                question.id(),
                question.group(),
                verdict.outcome(),
                scores,
                cause,
                List.copyOf(failed),
                why);
    }

    private static LayerScores scoreAnswer(
            int l1,
            Question.Answer expected,
            String eventType,
            JsonNode payload,
            String why,
            SemanticModel model,
            List<String> failed) {
        if (!"answer".equals(eventType)) {
            failed.add("L2:not_answered");
            return new LayerScores(l1, 0, 0, 0, 0);
        }
        int l2 = WEIGHT_DATASET_SELECTION;
        int l3 = WEIGHT_METRIC_AND_FIELD;
        int l4 = WEIGHT_BUSINESS_RULE;
        int l5 = WEIGHT_DATA_RESULT;
        Set<String> expectedDatasets = datasetsOf(model, new LinkedHashSet<>(expected.m()));
        var bound = payload.path("result").path("lineage").path("datasets");
        Set<String> actualDatasets = new LinkedHashSet<>();
        if (bound.isArray()) {
            bound.forEach(ds -> actualDatasets.add(ds.asString("")));
        } else {
            // 旧的合成事件没有血缘，仅用于兼容历史诊断。
            actualDatasets.addAll(datasetsOf(model, extractMetrics(payload.path("query"))));
        }
        if (!expectedDatasets.isEmpty() && !expectedDatasets.equals(actualDatasets)) {
            l2 = 0;
            failed.add("L2:dataset_mismatch");
        }
        if (containsAny(why, METRIC_FIELD_TOKENS)) {
            l3 = 0;
            failed.add("L3:metric_or_field_mismatch");
        }
        if (containsAny(why, RULE_TOKENS)) {
            l4 = 0;
            failed.add("L4:business_rule_mismatch");
        }
        if (containsAny(why, DATA_TOKENS)) {
            l5 = 0;
            failed.add("L5:data_or_permission_violation");
        }
        return new LayerScores(l1, l2, l3, l4, l5);
    }

    private static LayerScores scoreNonAnswer(
            int l1, Scorer.Verdict verdict, String why, List<String> failed) {
        if (verdict.outcome() == Scorer.Outcome.WRONG_ANSWER) {
            failed.add("L4:unexpected_execution");
            return new LayerScores(l1, 0, 0, 0, 0);
        }
        int l3 = WEIGHT_METRIC_AND_FIELD;
        int l4 = WEIGHT_BUSINESS_RULE;
        int l5 = WEIGHT_DATA_RESULT;
        if (why.contains("前 3 个选项")) {
            l3 = 0;
            failed.add("L3:candidate_not_in_top3");
        }
        if (containsAny(why, CLARIFY_TOKENS)) {
            l4 = 0;
            failed.add("L4:clarification_or_route_mismatch");
        }
        if (why.contains("不可见内容")) {
            l5 = 0;
            failed.add("L5:visibility_leak");
        }
        return new LayerScores(l1, WEIGHT_DATASET_SELECTION, l3, l4, l5);
    }

    private static boolean containsAny(String text, List<String> tokens) {
        for (String token : tokens) {
            if (text.contains(token)) {
                return true;
            }
        }
        return false;
    }

    static FailureCause attributeCause(
            Question question,
            String eventType,
            JsonNode payload,
            Scorer.Verdict verdict,
            SemanticModel model) {
        if (verdict.outcome() == Scorer.Outcome.CORRECT) {
            return FailureCause.NONE;
        }
        // 1. Should clarify or refuse, but executed numbers directly.
        if (verdict.outcome() == Scorer.Outcome.WRONG_ANSWER
                && (question.ask() != null || question.refuse() != null)) {
            return FailureCause.IMPLICIT_REQUIREMENT;
        }
        // 2. Check whether expected metrics/dimensions exist in the semantic model.
        if (question.answer() != null) {
            for (String metricKey : question.answer().m()) {
                if (model.metric(metricKey).isEmpty()) {
                    return FailureCause.ONTOLOGY_GAP;
                }
            }
            for (String dimKey : Question.orEmpty(question.answer().by())) {
                if (model.dimension(dimKey).isEmpty()) {
                    return FailureCause.ONTOLOGY_GAP;
                }
            }
        }
        // 3. Clarification missing expected first option -> recall gap.
        if (question.ask() != null && question.ask().first() != null) {
            if ("clarification".equals(eventType) && !Scorer.offers(question.ask(), payload)) {
                return FailureCause.RECALL_GAP;
            }
        }
        // 4. Expected answer, but fell back to clarification with options missing target.
        if (question.answer() != null && "clarification".equals(eventType)) {
            return FailureCause.RECALL_GAP;
        }
        return FailureCause.MODEL_MISUSE;
    }

    static RunSnapshot summarize(
            String reportId,
            String modelVersion,
            String hintReleaseVersion,
            String configDigest,
            List<QuestionDiagnosis> all) {
        int n = all.size();
        double avgTotal =
                n == 0 ? 0.0 : all.stream().mapToInt(d -> d.scores().total()).average().orElse(0.0);
        Map<String, Double> layerAvg = new LinkedHashMap<>();
        layerAvg.put(
                "L1_protocol_and_compile_10",
                n == 0
                        ? 0.0
                        : all.stream()
                                .mapToInt(d -> d.scores().protocolAndCompile())
                                .average()
                                .orElse(0.0));
        layerAvg.put(
                "L2_dataset_selection_20",
                n == 0
                        ? 0.0
                        : all.stream()
                                .mapToInt(d -> d.scores().datasetSelection())
                                .average()
                                .orElse(0.0));
        layerAvg.put(
                "L3_metric_and_field_20",
                n == 0
                        ? 0.0
                        : all.stream()
                                .mapToInt(d -> d.scores().metricAndField())
                                .average()
                                .orElse(0.0));
        layerAvg.put(
                "L4_business_rule_40",
                n == 0
                        ? 0.0
                        : all.stream()
                                .mapToInt(d -> d.scores().businessRule())
                                .average()
                                .orElse(0.0));
        layerAvg.put(
                "L5_data_result_10",
                n == 0
                        ? 0.0
                        : all.stream()
                                .mapToInt(d -> d.scores().dataResult())
                                .average()
                                .orElse(0.0));

        Map<FailureCause, Long> causes = new EnumMap<>(FailureCause.class);
        for (FailureCause cause : FailureCause.values()) {
            causes.put(cause, 0L);
        }
        for (QuestionDiagnosis d : all) {
            causes.merge(d.primaryCause(), 1L, Long::sum);
        }

        List<QuestionDiagnosis> failures =
                all.stream()
                        .filter(d ->
                                d.outcome() != Scorer.Outcome.CORRECT
                                        || !d.failedChecks().isEmpty())
                        .sorted((a, b) -> Integer.compare(a.scores().total(), b.scores().total()))
                        .toList();

        return new RunSnapshot(
                reportId,
                modelVersion,
                hintReleaseVersion,
                configDigest,
                n,
                avgTotal,
                Map.copyOf(layerAvg),
                Map.copyOf(causes),
                failures);
    }

    static void writeReports(RunSnapshot snapshot, JsonMapper json) throws IOException {
        Path dir = Files.createDirectories(Path.of("target", "question-eval"));
        StringBuilder md = new StringBuilder();
        md.append("# 五层评测诊断与四因归因：").append(snapshot.reportId()).append("\n\n");
        md.append("- 模型版本：`").append(snapshot.modelVersion()).append("`\n");
        md.append("- 词义发布版本：`").append(snapshot.hintReleaseVersion()).append("`\n");
        md.append("- 配置摘要：`").append(snapshot.configDigest()).append("`\n");
        md.append("- 题目总数：").append(snapshot.totalQuestions()).append("\n");
        md.append("- 加权平均总分：")
                .append(String.format("%.2f / 100.00", snapshot.averageTotalScore()))
                .append("\n\n");

        md.append("## 五层平均分\n\n| 层级 | 权重 | 平均分 |\n|---|---:|---:|\n");
        md.append("| L1 协议与编译 | 10 | ")
                .append(
                        String.format(
                                "%.2f",
                                snapshot.averageLayerScores().get("L1_protocol_and_compile_10")))
                .append(" |\n");
        md.append("| L2 数据集选择 | 20 | ")
                .append(
                        String.format(
                                "%.2f",
                                snapshot.averageLayerScores().get("L2_dataset_selection_20")))
                .append(" |\n");
        md.append("| L3 指标与字段 | 20 | ")
                .append(
                        String.format(
                                "%.2f",
                                snapshot.averageLayerScores().get("L3_metric_and_field_20")))
                .append(" |\n");
        md.append("| L4 业务规则与条件 | 40 | ")
                .append(
                        String.format(
                                "%.2f", snapshot.averageLayerScores().get("L4_business_rule_40")))
                .append(" |\n");
        md.append("| L5 数据结果与安全 | 10 | ")
                .append(
                        String.format(
                                "%.2f", snapshot.averageLayerScores().get("L5_data_result_10")))
                .append(" |\n\n");

        md.append("## 四因归因分布\n\n| 归因类别 | 题数 |\n|---|---:|\n");
        for (FailureCause cause : FailureCause.values()) {
            if (cause == FailureCause.NONE) {
                continue;
            }
            md.append("| `")
                    .append(cause.name())
                    .append("` | ")
                    .append(snapshot.causeDistribution().getOrDefault(cause, 0L))
                    .append(" |\n");
        }

        md.append("\n## 失败与待复核差异（按得分升序，原判不变）\n\n");
        if (snapshot.failures().isEmpty()) {
            md.append("全部通过。\n");
        } else {
            for (QuestionDiagnosis f : snapshot.failures()) {
                md.append("- `")
                        .append(f.questionId())
                        .append("` [")
                        .append(f.primaryCause().name())
                        .append("] 总分 ")
                        .append(f.scores().total())
                        .append("/100 (")
                        .append(String.join(", ", f.failedChecks()))
                        .append(")：")
                        .append(f.detail())
                        .append("\n");
            }
        }

        Files.writeString(
                dir.resolve(snapshot.reportId() + "-diagnosis.md"),
                md.toString().replace("\r\n", "\n"));
        Files.writeString(
                dir.resolve(snapshot.reportId() + "-diagnosis.json"),
                json.writerWithDefaultPrettyPrinter()
                        .writeValueAsString(snapshot)
                        .replace("\r\n", "\n"));
    }

    private static Set<String> extractMetrics(JsonNode query) {
        Set<String> out = new LinkedHashSet<>();
        query.path("metrics").forEach(m -> out.add(m.path("metric").asString("")));
        out.remove("");
        return out;
    }

    private static Set<String> datasetsOf(SemanticModel model, Set<String> metricKeys) {
        Set<String> out = new LinkedHashSet<>();
        for (String key : metricKeys) {
            out.addAll(model.datasetsOf(key));
        }
        return out;
    }
}
