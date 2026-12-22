package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.agent.nlq.EmptyAnswers;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.UsageRule;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Why an answer is empty. The demo data runs from 2026-08-17 to 2026-12-14. */
class EmptyAnswersTest {
  private static final AgentFixture F = new AgentFixture();
  private static final String SEEN = "以上只统计你的数据权限范围内的数据。";
  private final Scope alice = DemoModel.analyst("alice", "华东", "华南", "华北");
  private final Scope south = DemoModel.analyst("bob", "华南");

  @AfterEach
  void clean() {
    F.semantics.update(b -> b.removeRule("r1"));
  }

  private static Map<String, Object> ask(String question, Scope scope) {
    String sid = F.agent.createSession(scope, "空结果").id();
    F.agent.ask(sid, question, scope);
    return F.events.after(sid, 0).stream()
        .filter(e -> e.type().equals(EventType.ANSWER))
        .findFirst()
        .orElseThrow()
        .payload();
  }

  private static List<String> questions(Map<String, Object> answer) {
    return ((List<?>) answer.get("suggestions")).stream().map(String::valueOf).toList();
  }

  private static void allHaveFigures(Map<String, Object> answer, Scope scope) {
    assertThat(questions(answer)).isNotEmpty();
    for (String q : questions(answer)) {
      Map<String, Object> next = ask(q, scope);
      assertThat(next).as(q).doesNotContainKey("empty");
      assertThat(((QueryResult) next.get("result")).rows()).as(q).isNotEmpty();
    }
  }

  @Test
  void aPeriodWithoutDataNamesTheDaysThatHaveSome() {
    Map<String, Object> answer = ask("2026年5月GMV", alice);
    assertThat(answer).containsEntry("empty", true);
    assertThat(answer.get("text"))
        .isEqualTo("没有查到数据。2026年5月没有数据，符合其他条件的数据从 2026-08-17 到 2026-12-14。" + SEEN);
    assertThat(questions(answer)).containsExactly("2026年11月14日至2026年12月14日的GMV");
    allHaveFigures(answer, alice);
  }

  @Test
  void aValueOutsideTheRowRulesIsNotSaidToBeHidden() {
    Map<String, Object> answer = ask("上周华东GMV", south);
    assertThat(answer.get("text")).isEqualTo("没有查到数据。上周没有「大区：华东」的数据，有数据的大区是华南。" + SEEN);
    assertThat(questions(answer)).containsExactly("上周的GMV", "上周华南的GMV");
    allHaveFigures(answer, south);
  }

  @Test
  void onlyTheFilterAtFaultIsNamed() {
    Map<String, Object> answer = ask("上周华东直播按渠道GMV", south);
    assertThat(String.valueOf(answer.get("text"))).contains("大区：华东").doesNotContain("渠道：直播");
    allHaveFigures(answer, south);
  }

  @Test
  void aLimitNoGroupMeetsIsTheReason() {
    Map<String, Object> answer = ask("上周各大区GMV超过100亿", alice);
    assertThat(String.valueOf(answer.get("text")))
        .startsWith("没有符合数值条件的数据：GMV")
        .endsWith("去掉这个条件后有数据。" + SEEN);
    allHaveFigures(answer, alice);
  }

  @Test
  void severalReasonsAtOnceAreSaidAsSuch() {
    Map<String, Object> answer = ask("2026年5月华东GMV", south);
    assertThat(answer.get("text"))
        .isEqualTo(
            "没有查到数据。单独去掉时间或任何一个筛选条件，仍然没有数据。" + "不加筛选时，GMV的数据从 2026-08-17 到 2026-12-14。" + SEEN);
    assertThat(questions(answer)).isEmpty();
  }

  @Test
  void answersWithFiguresAreLeftAlone() {
    Map<String, Object> answer = ask("上周华东GMV", alice);
    assertThat(answer).doesNotContainKey("empty");
    assertThat(String.valueOf(answer.get("text"))).startsWith("GMV ");
  }

  /** 查数据日期会读到被拦截的日期，因此不给出日期，也不下结论。 */
  @Test
  void figuresAUsageRuleKeepsBackAreNotUsed() {
    F.semantics.update(b ->
        b.putRule(
            new UsageRule(
                "r1",
                "t1",
                "9 月以前的 GMV 还没有核对",
                List.of("gmv"),
                List.of(),
                LocalDate.of(2026, 8, 1),
                LocalDate.of(2026, 8, 31),
                UsageRule.Level.BLOCK,
                "sam")));
    Map<String, Object> answer = ask("2026年5月GMV", alice);
    assertThat(String.valueOf(answer.get("text"))).startsWith("没有查到数据（").doesNotContain("2026-");
    assertThat(questions(answer)).isEmpty();
  }

  private static EmptyAnswers.Advice explain(EmptyAnswers empties, String question, Scope scope) {
    SemanticModel model = F.semantics.current(scope.tenant());
    ParseOutcome.Understood u = (ParseOutcome.Understood) F.rules.parse(question, model, scope);
    return empties.explain(u, F.queries.execute(u.query(), scope), model, model, scope);
  }

  @Test
  void nothingIsClaimedOnceTheTimeIsUp() {
    AtomicLong now = new AtomicLong();
    // 每次读取时间都前进 1.5 秒，只够尝试一次。
    var slow = new EmptyAnswers(F.rules, F.queries, () -> now.getAndAdd(1_500_000_000L));
    EmptyAnswers.Advice advice = explain(slow, "上周华东GMV", south);
    assertThat(advice.reason()).isNull();
    assertThat(advice.questions()).isEmpty();
  }

  @Test
  void aQuerySayingMoreThanItsWordsIsNotExplained() {
    SemanticModel model = F.semantics.current("t1");
    ParseOutcome.Understood u = (ParseOutcome.Understood) F.rules.parse("2026年5月GMV", model, alice);
    SemanticQuery other =
        ((ParseOutcome.Understood) F.rules.parse("2026年5月华东GMV", model, alice)).query();
    var advice =
        new EmptyAnswers(F.rules, F.queries)
            .explain(
                new ParseOutcome.Understood(other, u.frame(), "verified-query"),
                F.queries.execute(other, alice),
                model,
                model,
                alice);
    assertThat(advice.reason()).isNull();
  }
}
