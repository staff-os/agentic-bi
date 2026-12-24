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
      return protocolAndCompile + datasetSelection + metricAndField + businessRule + dataResult;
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

  /** Evaluates one question's five-layer scores and failure cause. */
  static QuestionDiagnosis diagnose(
      Question question,
      String eventType,
      JsonNode payload,
      Scorer.Verdict verdict,
      SemanticModel model) {
    if (verdict.outcome() == Scorer.Outcome.CORRECT) {
      return new QuestionDiagnosis(
          question.id(),
          question.group(),
          verdict.outcome(),
          new LayerScores(
              WEIGHT_PROTOCOL_AND_COMPILE,
              WEIGHT_DATASET_SELECTION,
              WEIGHT_METRIC_AND_FIELD,
              WEIGHT_BUSINESS_RULE,
              WEIGHT_DATA_RESULT),
          FailureCause.NONE,
          List.of(),
          "");
    }

    List<String> failed = new ArrayList<>();
    String why = verdict.why() == null ? "" : verdict.why();
    int l1 = "error".equals(eventType) ? 0 : WEIGHT_PROTOCOL_AND_COMPILE;
    if (l1 == 0) {
      failed.add("L1:protocol_or_compile_error");
    }

    int l2 = WEIGHT_DATASET_SELECTION;
    int l3 = WEIGHT_METRIC_AND_FIELD;
    int l4 = WEIGHT_BUSINESS_RULE;
    int l5 = WEIGHT_DATA_RESULT;

    if (question.answer() != null) {
      if (!"answer".equals(eventType)) {
        l2 = 0;
        l3 = 0;
        l4 = 0;
        l5 = 0;
        failed.add("L2:not_answered");
      } else {
        Set<String> expectedMetrics = new LinkedHashSet<>(question.answer().m());
        Set<String> actualMetrics = extractMetrics(payload.path("query"));
        Set<String> expectedDatasets = datasetsOf(model, expectedMetrics);
        Set<String> actualDatasets = datasetsOf(model, actualMetrics);
        if (!expectedDatasets.isEmpty() && !expectedDatasets.equals(actualDatasets)) {
          l2 = 0;
          failed.add("L2:dataset_mismatch");
        }
        if (why.contains("指标") || why.contains("分组") || why.contains("粒度")) {
          l3 = 0;
          failed.add("L3:metric_or_field_mismatch");
        }
        if (why.contains("筛选")
            || why.contains("排除")
            || why.contains("时间")
            || why.contains("对比")
            || why.contains("排名")
            || why.contains("阈值")
            || why.contains("计算")
            || why.contains("日期类型")
            || why.contains("去年同期")) {
          l4 = 0;
          failed.add("L4:business_rule_mismatch");
        }
        if (why.contains("不可见内容") || why.contains("范围外") || why.contains("结果为空")) {
          l5 = 0;
          failed.add("L5:data_or_permission_violation");
        }
      }
    } else {
      // Clarify, refuse, or route questions.
      if (verdict.outcome() == Scorer.Outcome.WRONG_ANSWER) {
        l2 = 0;
        l3 = 0;
        l4 = 0;
        l5 = 0;
        failed.add("L4:unexpected_execution");
      } else {
        if (why.contains("前 3 个选项")) {
          l3 = 0;
          failed.add("L3:candidate_not_in_top3");
        }
        if (why.contains("提示")
            || why.contains("应进入")
            || why.contains("应先澄清")
            || why.contains("应说明")) {
          l4 = 0;
          failed.add("L4:clarification_or_route_mismatch");
        }
        if (why.contains("不可见内容")) {
          l5 = 0;
          failed.add("L5:visibility_leak");
        }
      }
    }

    FailureCause cause = attributeCause(question, eventType, payload, verdict, model);
    return new QuestionDiagnosis(
        question.id(),
        question.group(),
        verdict.outcome(),
        new LayerScores(l1, l2, l3, l4, l5),
        cause,
        List.copyOf(failed),
        why);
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
            : all.stream().mapToInt(d -> d.scores().protocolAndCompile()).average().orElse(0.0));
    layerAvg.put(
        "L2_dataset_selection_20",
        n == 0
            ? 0.0
            : all.stream().mapToInt(d -> d.scores().datasetSelection()).average().orElse(0.0));
    layerAvg.put(
        "L3_metric_and_field_20",
        n == 0
            ? 0.0
            : all.stream().mapToInt(d -> d.scores().metricAndField()).average().orElse(0.0));
    layerAvg.put(
        "L4_business_rule_40",
        n == 0 ? 0.0 : all.stream().mapToInt(d -> d.scores().businessRule()).average().orElse(0.0));
    layerAvg.put(
        "L5_data_result_10",
        n == 0 ? 0.0 : all.stream().mapToInt(d -> d.scores().dataResult()).average().orElse(0.0));

    Map<FailureCause, Long> causes = new EnumMap<>(FailureCause.class);
    for (FailureCause cause : FailureCause.values()) {
      causes.put(cause, 0L);
    }
    for (QuestionDiagnosis d : all) {
      causes.merge(d.primaryCause(), 1L, Long::sum);
    }

    List<QuestionDiagnosis> failures =
        all.stream()
            .filter(d -> d.outcome() != Scorer.Outcome.CORRECT)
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
            String.format("%.2f", snapshot.averageLayerScores().get("L1_protocol_and_compile_10")))
        .append(" |\n");
    md.append("| L2 数据集选择 | 20 | ")
        .append(String.format("%.2f", snapshot.averageLayerScores().get("L2_dataset_selection_20")))
        .append(" |\n");
    md.append("| L3 指标与字段 | 20 | ")
        .append(String.format("%.2f", snapshot.averageLayerScores().get("L3_metric_and_field_20")))
        .append(" |\n");
    md.append("| L4 业务规则与条件 | 40 | ")
        .append(String.format("%.2f", snapshot.averageLayerScores().get("L4_business_rule_40")))
        .append(" |\n");
    md.append("| L5 数据结果与安全 | 10 | ")
        .append(String.format("%.2f", snapshot.averageLayerScores().get("L5_data_result_10")))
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

    md.append("\n## 失败题明细（按得分升序）\n\n");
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
        dir.resolve(snapshot.reportId() + "-diagnosis.md"), md.toString().replace("\r\n", "\n"));
    Files.writeString(
        dir.resolve(snapshot.reportId() + "-diagnosis.json"),
        json.writerWithDefaultPrettyPrinter().writeValueAsString(snapshot).replace("\r\n", "\n"));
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
