package io.staffos.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.review.ReviewResult.Credibility;
import io.staffos.review.ReviewResult.Verdict;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReviewAgentTest {
  private final ReviewAgent agent = new ReviewAgent();
  private final Evidence byChannel =
      new Evidence(
          "e1",
          "GMV 按渠道",
          List.of("channel", "gmv", "gmv_wow"),
          List.of(
              Map.of("channel", "直播", "gmv", 1288828.3, "gmv_wow", -0.2786),
              Map.of("channel", "搜索", "gmv", 1284829.57, "gmv_wow", 0.0123)),
          false,
          "fp1");

  private AnalysisReport report(List<Claim> claims, Evidence... evidence) {
    return new AnalysisReport("t", "c", claims, List.of(evidence));
  }

  private static Claim fact(String text, Figure... figures) {
    return new Claim(text, Claim.Kind.FACT, List.of(figures), List.of());
  }

  @Test
  void passesWhenEveryFigureMatches() {
    ReviewResult r =
        agent.review(
            report(
                List.of(
                    fact(
                        "直播 GMV 周环比 -27.9%",
                        new Figure("直播环比", -0.279, "e1", Map.of("channel", "直播"), "gmv_wow")),
                    new Claim("直播推流故障是主要原因", Claim.Kind.INFERENCE, List.of(), List.of("e1"))),
                byChannel));
    assertThat(r.verdict()).isEqualTo(Verdict.PASS);
    assertThat(r.credibility()).isEqualTo(Credibility.HIGH);
    assertThat(r.checkedFigures()).isEqualTo(1);
  }

  @Test
  void failsOnWrongNumbersMissingRowsAndMissingEvidence() {
    ReviewResult r =
        agent.review(
            report(
                List.of(
                    fact(
                        "直播 GMV 130 万",
                        new Figure("直播 GMV", 1_300_000, "e1", Map.of("channel", "直播"), "gmv")),
                    fact("线下 GMV", new Figure("线下", 1, "e1", Map.of("channel", "线下"), "gmv")),
                    fact("推荐 GMV", new Figure("推荐", 1, "e9", Map.of(), "gmv"))),
                byChannel));
    assertThat(r.verdict()).isEqualTo(Verdict.FAIL);
    assertThat(r.credibility()).isEqualTo(Credibility.LOW);
    assertThat(r.issues()).extracting(ReviewResult.Issue::claim).containsExactly(0, 1, 2);
  }

  @Test
  void numbersWithoutFiguresAndBareInferencesAreInsufficient() {
    ReviewResult r =
        agent.review(
            report(
                List.of(
                    fact("GMV 下降了 28%"),
                    new Claim("可能是竞品活动导致", Claim.Kind.INFERENCE, List.of(), List.of())),
                byChannel));
    assertThat(r.verdict()).isEqualTo(Verdict.INSUFFICIENT_EVIDENCE);
    assertThat(r.issues()).hasSize(2);
  }

  @Test
  void unverifiedEvidenceCapsCredibility() {
    Evidence sql = new Evidence("s1", "SQL", List.of("n"), List.of(Map.of("n", 42)), true, "sql");
    ReviewResult r =
        agent.review(
            report(List.of(fact("共 42 单", new Figure("单数", 42, "s1", Map.of(), "n"))), sql));
    assertThat(r.verdict()).isEqualTo(Verdict.PASS);
    assertThat(r.credibility()).isEqualTo(Credibility.MEDIUM);
  }

  private static Period days(String start, String end) {
    return new Period(LocalDate.parse(start), LocalDate.parse(end));
  }

  private static Evidence over(String id, Period period) {
    return new Evidence(
        id, "GMV " + id, List.of("gmv"), List.of(Map.of("gmv", 42)), false, "fp", period);
  }

  @Test
  void evidenceMustCoverTheDatesAskedFor() {
    Period week = days("2026-12-07", "2026-12-13");
    List<Claim> claims = List.of(fact("GMV 42", new Figure("GMV", 42, "a", Map.of(), "gmv")));
    AnalysisReport report = report(claims, over("a", week), byChannel);
    assertThat(agent.review(report, week).verdict()).isEqualTo(Verdict.PASS);
    ReviewResult r = agent.review(report, days("2026-12-01", "2026-12-15"));
    assertThat(r.verdict()).isEqualTo(Verdict.FAIL);
    assertThat(r.issues())
        .extracting(ReviewResult.Issue::problem)
        .containsExactly("「GMV a」统计的是 2026-12-07 ~ 2026-12-13，问题要求 2026-12-01 ~ 2026-12-15");
  }

  @Test
  void withoutDatesAskedForTheEvidenceMustAgree() {
    Period week = days("2026-12-07", "2026-12-13");
    List<Claim> claims = List.of(fact("GMV 42", new Figure("GMV", 42, "a", Map.of(), "gmv")));
    assertThat(agent.review(report(claims, over("a", week), over("b", week))).passed()).isTrue();
    ReviewResult r =
        agent.review(report(claims, over("a", week), over("b", days("2026-11-01", "2026-11-30"))));
    assertThat(r.verdict()).isEqualTo(Verdict.FAIL);
    assertThat(r.issues().getFirst().problem()).contains("时间范围不一致", "2026-11-01 ~ 2026-11-30");
  }

  @Test
  void emptyReportsAreInsufficient() {
    assertThat(agent.review(report(List.of())).verdict()).isEqualTo(Verdict.INSUFFICIENT_EVIDENCE);
  }
}
