package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** A condition that cannot be expressed is asked about, never left out of the answer. */
class UnsupportedConditionsTest {
  private static final AgentFixture F = new AgentFixture();
  private final RuleBasedQuestionParser parser = new RuleBasedQuestionParser();
  private final Scope sam = DemoModel.steward("sam");

  private ParseOutcome parse(String q) {
    return parser.parse(q, F.semantics.current(), sam);
  }

  private QuestionFrame frame(String q) {
    assertThat(parse(q)).as(q).isInstanceOf(ParseOutcome.Understood.class);
    return ((ParseOutcome.Understood) parse(q)).frame();
  }

  @ParameterizedTest
  @CsvSource({
    "上上周GMV, 上周GMV",
    "11月的GMV, 本月的GMV",
    "去年11月的GMV, 本月的GMV",
    "2026年10月的订单数, 本月的订单数",
    "12月1日到12月7日的GMV, 近7天的GMV",
    "2026-11-01至2026-11-30的GMV, 本月的GMV",
    "前天的订单数, 昨天的订单数",
    "上周六的GMV, 上周每天的GMV",
    "今年上半年的GMV, 本月的GMV",
    "上月与本月的GMV, 上月的GMV",
    "昨天和今天的订单数, 昨天的订单数",
    "上周除了华东以外的GMV, 上周各大区的GMV",
    "上周除了华东和华南以外的GMV, 上周各大区的GMV",
    "上周不含直播的订单数, 上周各渠道的订单数",
    "上周GMV超过100万的省份, 上周GMV最高的省份",
    "上周订单数低于500单的渠道, 上周订单数最低的渠道",
    "上周各城市的GMV, 上周各大区的GMV",
    "上周GMV按城市拆开, 上周GMV按大区拆开",
    "上周分城市的GMV, 上周分大区的GMV",
    "双十一的GMV, 本月的GMV",
    "11月和12月的GMV, 本月的GMV",
    "上周一到周三的GMV, 上周每天的GMV",
    "前两周的GMV, 近7天的GMV",
    "本季度GMV环比, 本季度GMV同比",
    "本季度GMV比上季度, 本季度GMV同比",
  })
  void asksAndOffersAQuestionThatWorks(String question, String first) {
    ParseOutcome o = parse(question);
    assertThat(o).as(question).isInstanceOf(ParseOutcome.Clarify.class);
    List<String> offered = ((ParseOutcome.Clarify) o).questions(question);
    assertThat(offered.getFirst()).isEqualTo(first);
    offered.forEach(this::frame);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "上周一共多少订单数",
        "上周日均订单数",
        "本周三个渠道的GMV",
        "上周四大区的GMV",
        "近3月GMV",
        "最近三个月的GMV",
        "上个月GMV",
        "上周每天的GMV",
        "今年每个月的GMV",
        "上周各项GMV",
        "上周GMV分别是多少",
        "截至昨天本月GMV",
        "GMV比上周怎么样",
        "按时间看上周GMV",
        "上周GMV按周看趋势",
        "上周各大区各渠道的GMV",
        "上周GMV超过100万了吗",
        "近8周按渠道的GMV周趋势",
      })
  void ordinaryWordsAreNotMistakenForConditions(String question) {
    assertThat(frame(question).metrics()).isNotEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "本周GMV较上周, this_week, wow",
    "上周GMV比上上周多了多少, last_week, wow",
    "本月GMV和去年同期比, this_month, yoy",
    "昨天GMV比前一天怎么样, yesterday, dod",
    "上周GMV涨了多少, last_week, wow",
    "本月GMV比上月, this_month, mom",
    "上周GMV与上上周对比, last_week, wow",
    "今年GMV同比去年, ytd, yoy",
    "本月GMV比去年, this_month, yoy",
  })
  void theComparedPeriodIsNotThePeriodAskedFor(String question, String range, String compare) {
    QuestionFrame f = frame(question);
    assertThat(f.range()).isEqualTo(range);
    assertThat(f.compare()).isEqualTo(compare);
    assertThat(f.top()).isNull();
  }

  @Test
  void longerPeriodsAreCountedInMonths() {
    assertThat(frame("最近半年的GMV").n()).isEqualTo(6);
    assertThat(frame("近一年GMV趋势").n()).isEqualTo(12);
    assertThat(frame("近两个季度的GMV").n()).isEqualTo(6);
    assertThat(frame("今年上季度的GMV").range()).isEqualTo("last_quarter");
  }

  @Test
  void followUpsAskTooAndCanAddAMetric() {
    Turn turn = new Turn(frame("上周GMV"), null);
    var model = F.semantics.current();
    assertThat(parser.parse("上上周呢", model, sam, turn)).isInstanceOf(ParseOutcome.Clarify.class);
    assertThat(parser.parse("除了直播呢", model, sam, turn)).isInstanceOf(ParseOutcome.Clarify.class);
    var both = (ParseOutcome.Understood) parser.parse("也看看订单数", model, sam, turn);
    assertThat(both.frame().metrics()).containsExactly("gmv", "order_cnt");
  }

  @Test
  void aHiddenDimensionReadsLikeAnUnknownOne() {
    var alice = DemoModel.analyst("alice", "华东");
    var o = (ParseOutcome.Clarify) parser.parse("上周各品类GMV", F.semantics.current(), alice);
    assertThat(o.question()).isEqualTo("没有识别到「品类」这个维度，可以换成：");
    assertThat(o.options()).extracting(x -> x.label()).containsExactly("大区", "省份", "渠道");
  }

  @Test
  void aModelMayAnswerOnlyWhenItsQueryStatesTheCondition() {
    String q = "上周GMV超过100万的省份";
    String plain =
        "{\"version\":\"sq/1\",\"metrics\":[\"gmv\"],\"dimensions\":[\"province\"],\"time\":{\"range\":\"last_week\"}%s}";
    String having = ",\"having\":{\"field\":\"gmv\",\"op\":\"gt\",\"value\":1000000}";
    assertThat(modelled(q, plain.formatted(having))).isInstanceOf(ParseOutcome.Understood.class);
    assertThat(modelled(q, plain.formatted(""))).isInstanceOf(ParseOutcome.Clarify.class);
    String other = "{\"version\":\"sq/1\",\"metrics\":[\"order_cnt\"]}";
    assertThat(modelled(q, other)).isInstanceOf(ParseOutcome.Clarify.class);
  }

  private ParseOutcome modelled(String question, String reply) {
    return new LlmQuestionParser((system, user) -> reply, F.queries, parser)
        .parse(question, F.semantics.current(), sam);
  }
}
