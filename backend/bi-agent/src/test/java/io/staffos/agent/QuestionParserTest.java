package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.agent.route.Intent;
import io.staffos.agent.route.IntentRouter;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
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
  void repeatedGroupingWordsOutsideMetricNamesAreKept() {
    var model = F.semantics.current();
    var city = rename(model, "province", "城市");
    var changed =
        model.toBuilder()
            .putDimension(city)
            .putMetric(model.metric("gmv").orElseThrow().withSynonym("城市客流量"))
            .build();
    for (String text : List.of("上周城市客流量，按城市拆开", "上周各城市的城市客流量", "按城市看上周城市客流量")) {
      var answer = (ParseOutcome.Understood) parser.parse(text, changed, alice);
      assertThat(answer.frame().dimensions()).as(text).containsExactly("province");
    }
    assertThat(
            ((ParseOutcome.Understood) parser.parse("上周城市客流量", changed, alice))
                .frame()
                .dimensions())
        .isEmpty();
  }

  private static Dimension rename(SemanticModel model, String key, String name) {
    var dim = model.dimension(key).orElseThrow();
    return new Dimension(
        key, name, List.of(), dim.domain(), dim.type(), dim.parent(), dim.values());
  }

  @Test
  void sameNamedDimensionsUseTheCurrentOrInheritedMetric() {
    var base = F.semantics.current();
    var model =
        base.toBuilder()
            .putDimension(rename(base, "channel", "设备"))
            .putDimension(rename(base, "category", "设备"))
            .build();
    var scope = DemoModel.steward("sam");
    for (var item : Map.of("GMV", "channel", "期末库存", "category").entrySet()) {
      var question = "上周" + item.getKey();
      var previous = ((ParseOutcome.Understood) parser.parse(question, model, scope)).frame();
      var next =
          (ParseOutcome.Understood) parser.parse("按设备拆开", model, scope, new Turn(previous, null));
      assertThat(next.frame().dimensions()).containsExactly(item.getValue());
      var direct = (ParseOutcome.Understood) parser.parse(question + "，按设备拆开", model, scope);
      assertThat(direct.frame().dimensions()).containsExactly(item.getValue());
      var limited = AgentService.limitTo(model, model.datasetsOf(previous.metrics().getFirst()));
      assertThat(
              ((ParseOutcome.Understood)
                      parser.parse("按设备拆开", limited, scope, new Turn(previous, null)))
                  .frame()
                  .dimensions())
          .containsExactly(item.getValue());
    }
  }

  @Test
  void ambiguousDimensionsOnOneSourceRequireAnExplicitChoice() {
    var base = F.semantics.current();
    var model =
        base.toBuilder()
            .putDimension(rename(base, "channel", "归属"))
            .putDimension(rename(base, "province", "归属"))
            .build();
    String q = "按归属拆开上周GMV";
    var clarification = (ParseOutcome.Clarify) parser.parse(q, model, alice);
    assertThat(clarification.options()).hasSize(2);
    var choice = new Turn.Choice("value", "归属", "province", "省份");
    var chosen = (ParseOutcome.Understood) parser.parse(q, model, alice, new Turn(null, choice));
    assertThat(chosen.frame().dimensions()).containsExactly("province");
  }

  @Test
  void modelCannotDropAnExplicitGroupingOrSeeOutOfScopeDimensions() {
    var model = AgentService.limitTo(F.semantics.current(), List.of("ds_trade"));
    assertThat(model.dimension("category")).isEmpty();
    var llm =
        new LlmQuestionParser(
            (s, u) -> {
              assertThat(s).doesNotContain("category");
              return "{\"version\":\"sq/1\",\"metrics\":[\"gmv\"],\"time\":{\"range\":\"last_week\"}}";
            },
            F.queries,
            parser);
    var parsed = (ParseOutcome.Understood) llm.parse("上周GMV，按渠道拆开", model, alice);
    assertThat(parsed.frame().dimensions()).containsExactly("channel");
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
