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
  private final RuleBasedQuestionParser parser =
      new RuleBasedQuestionParser(() -> AgentFixture.ANCHOR);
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
    "国庆的GMV, 本月的GMV",
    "双十一期间的GMV, 本月的GMV",
    "本周六的GMV, 本周每天的GMV",
    "明年1月的GMV, 1月的GMV",
    "2027年1月的GMV, 本月的GMV",
    "11月底的GMV, 本月的GMV",
    "每周一的GMV, 本周每天的GMV",
    "前两周的GMV, 近7天的GMV",
    "上月与本月的GMV, 上月的GMV",
    "昨天和今天的订单数, 昨天的订单数",
    "11月和12月的GMV, 11月的GMV",
    "本季度GMV环比, 本季度GMV同比",
    "本季度GMV比上季度, 本季度GMV同比",
    "本季度GMV涨了多少, 本季度GMV同比",
    "11月1日到11月20日GMV环比, 11月1日到11月20日GMV同比",
    "上周工作日的GMV, 上周的GMV",
    "11月比9月GMV涨了多少, 11月GMV涨了多少",
    "上周其他渠道的GMV, 上周渠道的GMV",
    "上周各城市的GMV, 上周各大区的GMV",
    "上周GMV按城市拆开, 上周GMV按大区拆开",
    "上周分城市的GMV, 上周分大区的GMV",
    "上周哪个城市GMV最高, 上周哪个大区GMV最高",
    "上周各门店的GMV, 上周各大区的GMV",
    "上周GMV环比超过10%的省份, 上周GMV环比的省份",
    "上周GMV在100万左右的省份, 上周GMV的省份",
    "上周转化率高于5的渠道, 上周转化率的渠道",
    "上周超过100元的订单数, 上周的订单数",
    "上周新客的GMV, 上周的GMV",
    "上周VIP用户各渠道的GMV, 上周各渠道的GMV",
    "上周除了新客以外的GMV, 上周的GMV",
    "上周日均订单数, 上周订单数",
    "上周各渠道GMV占比, 上周各渠道GMV",
    "上周GMV增速, 上周GMV环比",
    "上周退款金额占GMV比例, 上周退款金额和GMV",
    "上周GMV前10%的省份, 上周GMV的省份",
    "上周GMV超过平均值的省份, 上周GMV的省份",
    "上周GMV超过上上周的省份, 上周GMV的省份",
    "上周未支付订单数, 上周支付订单数",
    "上周有效订单数, 上周订单数",
    "上周GMV不包括退款, 上周GMV",
    "近7天不含周末的GMV, 近7天的GMV",
    "上周除了GMV最高的省份以外的GMV, 上周的GMV",
    "11.11的GMV, GMV",
    "上周净GMV, 上周GMV",
    "今年各季度GMV, 今年每月GMV",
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
        "麻烦帮我看一下上周公司整体的GMV数据",
        "想知道目前各渠道的GMV情况怎么样",
        "GMV最高的省份是哪个",
        "今年上季度的订单数",
        "上周各省份GMV前三名",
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
    assertThat(parser.parse("国庆呢", model, sam, turn)).isInstanceOf(ParseOutcome.Clarify.class);
    var unread = (ParseOutcome.Clarify) parser.parse("那新客呢", model, sam, turn);
    assertThat(unread.question()).contains("「新客」");
    assertThat(unread.questions("那新客呢")).contains("按渠道拆开");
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
    String head = "{\"version\":\"sq/1\",\"metrics\":[\"gmv\"]";
    String week = ",\"time\":{\"range\":\"last_week\"}}";
    String offline = ",\"filters\":{\"field\":\"channel\",\"op\":\"ne\",\"value\":\"线下\"}";
    String holiday = ",\"time\":{\"range\":{\"start\":\"2026-10-01\",\"end\":\"2026-10-07\"}}}";
    assertModel("上周线上的GMV", head + offline + week, head + week);
    assertModel("国庆的GMV", head + holiday, head + week);
    assertModel("上周各城市的GMV", head + ",\"dimensions\":[\"province\"]" + week, head + week);
    // 没有识别到指标时，其他条件也不能丢。
    assertModel("上周除了华东以外卖了多少钱", head + excluding("华东") + week, head + week);
    // 规则能理解的条件，模型漏掉时用规则的结果。
    var ruled = (ParseOutcome.Understood) modelled("上周除了华东以外的GMV", head + week);
    assertThat(ruled.source()).isEqualTo("rule");
    assertThat(ruled.frame().excluded()).containsKey("area");
  }

  private static String excluding(String area) {
    return ",\"filters\":{\"field\":\"area\",\"op\":\"ne\",\"value\":\"" + area + "\"}";
  }

  private void assertModel(String question, String stated, String dropped) {
    assertThat(modelled(question, stated)).as(question).isInstanceOf(ParseOutcome.Understood.class);
    assertThat(modelled(question, dropped)).as(question).isInstanceOf(ParseOutcome.Clarify.class);
  }

  private ParseOutcome modelled(String question, String reply) {
    return new LlmQuestionParser((system, user) -> reply, F.queries, parser)
        .parse(question, F.semantics.current(), sam);
  }
}
