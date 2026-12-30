package io.staffos.app.eval;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class EvaluationDiagnosisTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final SemanticModel MODEL = DemoModel.load(LocalDate.of(2026, 12, 15));

    private static Question.Answer simpleAnswer(String metric) {
        return new Question.Answer(
                List.of(metric),
                List.of(),
                null,
                null,
                "last_week",
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                false,
                null,
                null,
                null,
                null,
                null);
    }

    @Test
    void correctVerdictScoresFullHundredWithNoFailureCause() throws Exception {
        Question q =
                new Question(
                        "q1",
                        "基础",
                        "上周GMV",
                        null,
                        null,
                        null,
                        null,
                        simpleAnswer("gmv"),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null);
        JsonNode payload = JSON.readTree("{\"query\":{\"metrics\":[{\"metric\":\"gmv\"}]}}");

        var result =
                EvaluationDiagnosis.diagnose(
                        q,
                        "answer",
                        payload,
                        new Scorer.Verdict(Scorer.Outcome.CORRECT, ""),
                        MODEL);

        assertThat(result.scores().total()).isEqualTo(100);
        assertThat(result.primaryCause()).isEqualTo(EvaluationDiagnosis.FailureCause.NONE);
        assertThat(result.failedChecks()).isEmpty();
        var wrongSource =
                EvaluationDiagnosis.diagnose(
                        q,
                        "answer",
                        JSON.readTree(
                                "{\"result\":{\"lineage\":{\"datasets\":[\"ds_inventory\"]}}}"),
                        new Scorer.Verdict(Scorer.Outcome.CORRECT, ""),
                        MODEL);
        assertThat(wrongSource.outcome()).isEqualTo(Scorer.Outcome.CORRECT);
        assertThat(wrongSource.failedChecks()).containsExactly("L2:dataset_mismatch");
    }

    @Test
    void unexpectedExecutionOnAskQuestionAttributesToImplicitRequirement() throws Exception {
        Question q =
                new Question(
                        "q2",
                        "模糊",
                        "上周生意怎么样",
                        null,
                        null,
                        null,
                        null,
                        null,
                        new Question.Ask("GMV", "请选择指标"),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null);
        JsonNode payload = JSON.readTree("{\"result\":{\"rows\":[{\"gmv\":100}]}}");

        var result =
                EvaluationDiagnosis.diagnose(
                        q,
                        "answer",
                        payload,
                        new Scorer.Verdict(Scorer.Outcome.WRONG_ANSWER, "应先澄清，实际为 answer"),
                        MODEL);

        assertThat(result.scores().businessRule()).isZero();
        assertThat(result.primaryCause())
                .isEqualTo(EvaluationDiagnosis.FailureCause.IMPLICIT_REQUIREMENT);
    }

    @Test
    void missingTopThreeCandidateAttributesToRecallGap() throws Exception {
        Question q =
                new Question(
                        "q3",
                        "模糊",
                        "仓库里还剩多少货",
                        null,
                        null,
                        null,
                        null,
                        null,
                        new Question.Ask("期末库存", null),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null);
        JsonNode payload = JSON.readTree("{\"options\":[{\"label\":\"GMV\"},{\"label\":\"订单数\"}]}");

        var result =
                EvaluationDiagnosis.diagnose(
                        q,
                        "clarification",
                        payload,
                        new Scorer.Verdict(Scorer.Outcome.MISSED, "前 3 个选项没有「期末库存」"),
                        MODEL);

        assertThat(result.scores().metricAndField()).isZero();
        assertThat(result.primaryCause()).isEqualTo(EvaluationDiagnosis.FailureCause.RECALL_GAP);
    }

    @Test
    void unknownExpectedMetricAttributesToOntologyGap() throws Exception {
        Question q =
                new Question(
                        "q4",
                        "缺口",
                        "上周毛利率",
                        null,
                        null,
                        null,
                        null,
                        simpleAnswer("nonexistent_margin_metric"),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null);
        JsonNode payload = JSON.readTree("{\"options\":[]}");

        var result =
                EvaluationDiagnosis.diagnose(
                        q,
                        "clarification",
                        payload,
                        new Scorer.Verdict(Scorer.Outcome.MISSED, "应直接回答，实际为 clarification"),
                        MODEL);

        assertThat(result.primaryCause()).isEqualTo(EvaluationDiagnosis.FailureCause.ONTOLOGY_GAP);
    }

    @Test
    void ruleMismatchOnRecalledMetricAttributesToModelMisuse() throws Exception {
        Question q =
                new Question(
                        "q5",
                        "条件",
                        "上周华东GMV",
                        null,
                        null,
                        null,
                        null,
                        simpleAnswer("gmv"),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null);
        JsonNode payload = JSON.readTree("{\"query\":{\"metrics\":[{\"metric\":\"gmv\"}]}}");

        var result =
                EvaluationDiagnosis.diagnose(
                        q,
                        "answer",
                        payload,
                        new Scorer.Verdict(Scorer.Outcome.WRONG_ANSWER, "筛选：应为 {area=[华东]}，实际 {}"),
                        MODEL);

        assertThat(result.scores().businessRule()).isZero();
        assertThat(result.scores().metricAndField())
                .isEqualTo(EvaluationDiagnosis.WEIGHT_METRIC_AND_FIELD);
        assertThat(result.primaryCause()).isEqualTo(EvaluationDiagnosis.FailureCause.MODEL_MISUSE);
    }
}
