package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.route.Intent;
import io.staffos.agent.route.IntentRouter;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QuestionParserTest {
  private static final AgentFixture F = new AgentFixture();
  private final RuleBasedQuestionParser parser = new RuleBasedQuestionParser();
  private final Scope alice = DemoModel.steward("alice");

  private QuestionFrame frame(String q) {
    ParseOutcome o = parser.parse(q, F.semantics.current(), alice);
    assertThat(o).isInstanceOf(ParseOutcome.Understood.class);
    return ((ParseOutcome.Understood) o).frame();
  }

  @ParameterizedTest
  @CsvSource({
    "为什么上周华东GMV下滑了, ANALYSIS",
    "生成上周经营周报, REPORT",
    "上周各渠道GMV, QUERY",
    "本月支付转化率是多少, QUERY",
  })
  void routesByIntent(String message, Intent intent) {
    assertThat(new IntentRouter(F.skills).route(message)).isEqualTo(intent);
  }

  @Test
  void verifiedQuestionsUseTheVerifiedQuery() {
    ParseOutcome o = parser.parse("上周各渠道的 GMV？", F.semantics.current(), alice);
    assertThat(((ParseOutcome.Understood) o).source())
        .isEqualTo("verified:vq_channel_gmv_last_week");
  }

  @Test
  void recognizesFiltersGroupsRankingAndTime() {
    QuestionFrame f = frame("上周华东区各省份的成交额前3名");
    assertThat(f.metrics()).containsExactly("gmv");
    assertThat(f.filters()).isEqualTo(Map.of("area", List.of("华东")));
    assertThat(f.dimensions()).containsExactly("province");
    assertThat(f.top()).isEqualTo(3);
    assertThat(f.range()).isEqualTo("last_week");
  }

  @Test
  void recognizesTrendsAndComparisons() {
    QuestionFrame trend = frame("近7天支付转化率趋势");
    assertThat(trend.metrics()).containsExactly("pay_cvr");
    assertThat(trend.range()).isEqualTo("last_n_days");
    assertThat(trend.n()).isEqualTo(7);
    assertThat(trend.grain()).isEqualTo("day");
    assertThat(frame("近十二周GMV走势").n()).isEqualTo(12);
    assertThat(frame("本月GMV环比").compare()).isEqualTo("mom");
    assertThat(frame("上周订单数环比").compare()).isEqualTo("wow");
    assertThat(frame("去年GMV同比").compare()).isEqualTo("yoy");
    assertThat(frame("上周直播渠道的单量").filters()).isEqualTo(Map.of("channel", List.of("直播")));
  }

  @Test
  void asksWhenNoMetricIsRecognized() {
    ParseOutcome o = parser.parse("上周卖得怎么样", F.semantics.current(), alice);
    assertThat(o).isInstanceOf(ParseOutcome.Clarify.class);
    assertThat(((ParseOutcome.Clarify) o).options()).isNotEmpty();
  }

  @Test
  void hiddenMetricsAreNotRecognized() {
    ParseOutcome o = parser.parse("上周库存", F.semantics.current(), DemoModel.analyst("a", "华东"));
    assertThat(o).isInstanceOf(ParseOutcome.Clarify.class);
  }

  @Test
  void modelOutputIsCheckedRepairedOrDiscarded() {
    AtomicInteger calls = new AtomicInteger();
    LlmQuestionParser repaired =
        new LlmQuestionParser(
            (system, user) ->
                calls.incrementAndGet() == 1
                    ? "```json {\"version\":\"sq/1\",\"metrics\":[\"gmvv\"]} ```"
                    : "{\"version\":\"sq/1\",\"metrics\":[\"refund_amount\"],\"time\":{\"range\":\"last_month\"}}",
            F.queries,
            parser);
    ParseOutcome o = repaired.parse("上个月退了多少钱", F.semantics.current(), alice);
    assertThat(((ParseOutcome.Understood) o).source()).isEqualTo("model");
    assertThat(((ParseOutcome.Understood) o).query().metrics().get(0).metric())
        .isEqualTo("refund_amount");
    assertThat(calls).hasValue(2);

    LlmQuestionParser broken =
        new LlmQuestionParser((s, u) -> "SELECT * FROM fct_trade_di", F.queries, parser);
    ParseOutcome fallback = broken.parse("上周GMV", F.semantics.current(), alice);
    assertThat(((ParseOutcome.Understood) fallback).source()).isEqualTo("rule");
  }

  @Test
  void modelPromptListsOnlyWhatTheUserCanSee() {
    java.util.concurrent.atomic.AtomicReference<String> prompt =
        new java.util.concurrent.atomic.AtomicReference<>();
    new LlmQuestionParser(
            (system, user) -> {
              prompt.set(system);
              return "{}";
            },
            F.queries,
            parser)
        .parse("上周退款情况", F.semantics.current(), DemoModel.analyst("a", "华东"));
    assertThat(prompt.get())
        .contains("gmv：GMV")
        .contains("channel：渠道")
        .doesNotContain("stock_qty")
        .doesNotContain("{{");
  }
}
