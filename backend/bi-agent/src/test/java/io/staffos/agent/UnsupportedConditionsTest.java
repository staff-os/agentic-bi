package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Metric;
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
        "上周工作日的GMV, 上周的GMV",
        "11月比9月GMV涨了多少, 11月GMV涨了多少",
        "上周其他渠道的GMV, 上周渠道的GMV",
        "上周各城市的GMV, 上周各大区的GMV",
        "上周GMV按城市拆开, 上周GMV按大区拆开",
        "上周分城市的GMV, 上周分大区的GMV",
        "上周哪个城市GMV最高, 上周哪个大区GMV最高",
        "上周各门店的GMV, 上周各大区的GMV",
        "上周GMV在100万左右的省份, 上周GMV的省份",
        "上周转化率高于5的渠道, 上周转化率的渠道",
        "上周超过100元的订单数, 上周的订单数",
        "上周新客的GMV, 上周的GMV",
        "上周VIP用户各渠道的GMV, 上周各渠道的GMV",
        "上周除了新客以外的GMV, 上周的GMV",
        "上周GMV增速, 上周GMV环比",
        "上周GMV超过上上周的省份, 上周GMV的省份",
        "上周未支付订单数, 上周支付订单数",
        "上周有效订单数, 上周订单数",
        "上周GMV不包括退款, 上周GMV",
        "近7天不含周末的GMV, 近7天的GMV",
        "上周除了GMV最高的省份以外的GMV, 上周的GMV",
        "11.11的GMV, GMV",
        "上周净GMV, 上周GMV",
        "期末库存值多少钱, 期末库存",
        "上周退款金额到账天数, 上周退款金额",
        "上周退款金额和件数, 上周退款金额",
        "上周件数和退款金额, 上周退款金额",
        "上周退款金额有几笔, 上周退款金额",
        "上周各省份GMV和毛利润, 上周各省份GMV",
        "上周支付转化率和客单价, 上周支付转化率",
        "上周GMV、订单数和客单价, 上周GMV、订单数",
        "上周GMV和压仓量, 上周GMV",
        "上周GMV成本高不高, 上周GMV",
        "上周GMV来自多少人, 上周GMV",
        "上周和GMV一起看退货款, 上周和GMV一起看",
        "'上周GMV，再看看利润', 上周GMV",
        "'上周退款金额，顺便看下退货件数', 上周退款金额",
        "上周期末库存金额, 上周期末库存",
        "上周期末库存总额, 上周期末库存",
        "上周期末库存货值, 上周期末库存",
        "上周期末库存周转天数, 上周期末库存",
        "上周期末库存额, 上周期末库存",
        "上周GMV利润率, 上周GMV",
        "上周GMV毛利率, 上周GMV",
        "上周GMV客单价, 上周GMV",
        "上周GMV税后, 上周GMV",
        "上周GMV明细, 上周GMV",
        "上周GMV去重, 上周GMV",
        "上周GMV件数, 上周GMV",
        "上周GMV率, 上周GMV",
        "上周订单数取消率, 上周订单数",
        "上周GMV达标率, 上周GMV",
        "上周GMV按城市, 上周GMV按大区",
        "上周GMV按小时, 上周GMV",
        "上周GMV，自营, 上周GMV",
        "上周GMV，移动端, 上周GMV",
        "上周退款金额比GMV, 上周退款金额和GMV",
        "上周GMV-退款金额, 上周GMV和退款金额",
        "上周GMV减退款金额, 上周GMV和退款金额",
        "上周GMV减去退款金额, 上周GMV和退款金额",
        "上周GMV扣掉退款金额, 上周GMV和退款金额",
        "上周GMV+退款金额, 上周GMV和退款金额",
        "上周GMV加退款金额, 上周GMV和退款金额",
        "上周GMV乘以订单数, 上周GMV和订单数",
        "上周GMV和退款金额之和, 上周GMV和退款金额",
        "上周GMV和退款金额的差, 上周GMV和退款金额",
        "上周GMV/订单数/退款金额, 上周GMV和订单数和退款金额",
        "上周GMV×2, 上周GMV",
        "上周直播GMV/全部GMV, 上周直播GMV和全部GMV",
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
                "上周期末库存有多少件",
                "上周GMV金额是多少",
                "上周GMV总额有多少钱",
                "上周订单数有多少单",
                "上周GMV和订单数的金额与单数",
                "上周GMV金额超过100万的省份",
                "上周GMV给个数",
                "上周GMV怎么评价",
                "上周GMV尽快发我一下",
                "上周退款金额，按发起退款时间统计",
                "上周期末库存件数",
                "上周GMV总额",
                "上周订单数总量",
                "上周各渠道/省份GMV",
                "12/1到12/7的GMV",
                "上周GMV、订单数",
                "上周GMV和订单数对比",
                "上周GMV与订单数的商品情况",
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
        "本月GMV比上月GMV多多少, this_month, mom",
        "本周GMV比上周GMV, this_week, wow",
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
        for (String more : List.of("乘以订单数呢", "-退款金额", "那减去退款金额呢？")) {
            var asked = (ParseOutcome.Clarify) parser.parse(more, model, sam, turn);
            assertThat(asked.question()).as(more).contains("还不能直接计算");
            var listed =
                    (ParseOutcome.Understood)
                            parser.parse(asked.questions(more).getFirst(), model, sam, turn);
            assertThat(listed.frame().metrics()).as(more).hasSize(2).startsWith("gmv");
        }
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
        String head = "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"]";
        String week = ",\"time\":{\"range\":\"last_week\"}}";
        String offline = ",\"filters\":{\"field\":\"channel\",\"op\":\"ne\",\"value\":\"线下\"}";
        String holiday = ",\"time\":{\"range\":{\"start\":\"2026-10-01\",\"end\":\"2026-10-07\"}}}";
        assertModel("上周线上的GMV", head + offline + week, head + week);
        // 没有租户节假日安排时，模型返回看起来合理的日期也不能作为节假日依据。
        assertThat(modelled("国庆的GMV", head + holiday)).isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(modelled("国庆的GMV", head + week)).isInstanceOf(ParseOutcome.Clarify.class);
        var imported = new AgentFixture(null, AgentFixture.holidays(2026));
        for (String answer : List.of(head + holiday, head + week)) {
            var llm =
                    new LlmQuestionParser(
                            (s, u) -> answer,
                            imported.queries,
                            new RuleBasedQuestionParser(imported.queries));
            var parsed =
                    (ParseOutcome.Understood)
                            llm.parse("国庆的GMV", imported.semantics.current(sam), sam);
            assertThat(parsed.query().time().range().start())
                    .isEqualTo(java.time.LocalDate.of(2026, 10, 1));
            assertThat(parsed.query().time().range().end())
                    .isEqualTo(java.time.LocalDate.of(2026, 10, 7));
            assertThat(parsed.source()).isEqualTo(answer.equals(head + holiday) ? "model" : "rule");
        }
        // 城市和省份属于不同粒度，不可用任意分组通过校验。
        assertThat(modelled("上周各城市的GMV", head + ",\"dimensions\":[\"province\"]" + week))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(modelled("上周各城市的GMV", head + week)).isInstanceOf(ParseOutcome.Clarify.class);
        // 没有识别到指标时，其他条件也不能丢。
        assertModel("上周除了华东以外卖了多少钱", head + excluding("华东") + week, head + week);
        // 规则能理解的条件，模型漏掉时用规则的结果。
        var ruled = (ParseOutcome.Understood) modelled("上周除了华东以外的GMV", head + week);
        assertThat(ruled.source()).isEqualTo("rule");
        assertThat(ruled.frame().excluded()).containsKey("area");
    }

    /** 计量词必须有依据，单位不明或不匹配时先询问。 */
    @ParameterizedTest
    @CsvSource({
        "万件, 金额, true",
        "万件, 件数, false",
        "万元, 件数, true",
        "元, 有多少张, true",
        "元, 几箱, true",
        "张, 有多少张, false",
        "万册, 多少册, false",
        "元/单, 金额, false",
        "单/人, 人数, true",
        "PV, 金额, true",
        "'', 金额, true",
        "人, 金额, true",
        "人, 人数, false",
        "次, 人数, true",
        "个, 件数, true",
        "%, 数量, true",
    })
    void theUnitOfAMetricDecidesWhichFigureItGives(String unit, String said, boolean asks) {
        var m = F.semantics.current().metric("stock_qty").orElseThrow();
        var counted =
                new Metric(
                        m.key(),
                        m.name(),
                        m.synonyms(),
                        m.description(),
                        m.domain(),
                        m.type(),
                        unit,
                        m.format(),
                        m.polarity(),
                        m.defaultCaliber(),
                        m.owner(),
                        m.dependsOn(),
                        m.offline());
        var model = F.semantics.current().toBuilder().putMetric(counted).build();
        assertThat(parser.parse("上周期末库存" + said, model, sam))
                .isInstanceOf(asks ? ParseOutcome.Clarify.class : ParseOutcome.Understood.class);
    }

    @Test
    void aSingleClassifierMustNotBeSilentlyDropped() {
        var result = parser.parse("上周退款金额有多少张", F.semantics.current(), sam);
        assertThat(result).isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(((ParseOutcome.Clarify) result).question()).contains("张");
    }

    @Test
    void followUpsAskAboutFiguresTheMetricDoesNotGive() {
        var model = F.semantics.current();
        Turn turn = new Turn(frame("上周GMV"), null);
        var items = (ParseOutcome.Clarify) parser.parse("那件数呢", model, sam, turn);
        assertThat(items.question()).contains("GMV", "件数");
        assertThat(items.questions("那件数呢")).contains("按渠道拆开");
        assertThat(parser.parse("那金额呢", model, sam, turn))
                .isInstanceOf(ParseOutcome.Understood.class);
        // 换了话题又没说指标时，先问指标，不拿上一轮的指标来比。
        var other = (ParseOutcome.Clarify) parser.parse("客单价", model, sam, turn);
        assertThat(other.question()).startsWith("没有识别到要看的指标");
    }

    @Test
    void aUnitBelongsToItsMetricEvenWhenNamesRepeat() {
        for (String question : List.of("上周GMV和期末库存金额", "上周期末库存金额和GMV", "上周GMV和库存件数、库存金额")) {
            var ask = (ParseOutcome.Clarify) parse(question);
            assertThat(ask.question()).contains("期末库存", "件", "金额");
            ask.questions(question).forEach(this::frame);
        }
        assertThat(frame("上周订单数和GMV，单数与金额都要").metrics())
                .containsExactlyInAnyOrder("order_cnt", "gmv");
        assertThat(frame("上周GMV金额和订单数有几笔").metrics()).containsExactlyInAnyOrder("gmv", "order_cnt");
        assertThat(parse("上周订单数金额和GMV单数")).isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(parse("上周GMV按发起退款时间统计")).isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(parse("上周退款金额按到账时间统计")).isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void fullMetricNamesTakePrecedenceAndVisibilityStillApplies() {
        var base = F.semantics.current();
        var model =
                base.toBuilder()
                        .putMetric(base.metric("refund_amount").orElseThrow().withSynonym("期末库存金额"))
                        .build();
        var result = (ParseOutcome.Understood) parser.parse("昨天期末库存金额", model, sam);
        assertThat(result.frame().metrics()).containsExactly("refund_amount");
        var oral = (ParseOutcome.Understood) parser.parse("昨天期末库存值多少钱", model, sam);
        assertThat(oral.frame().metrics()).containsExactly("refund_amount");
        var ambiguous =
                model.toBuilder()
                        .putMetric(base.metric("gmv").orElseThrow().withSynonym("期末库存金额"))
                        .build();
        assertThat(parser.parse("昨天期末库存值多少钱", ambiguous, sam))
                .isInstanceOf(ParseOutcome.Clarify.class);
        var restricted = DemoModel.analyst("east", "华东");
        assertThat(parser.parse("上周期末库存金额", base, restricted))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void unrelatedModelFieldsNeverSatisfyAMissingRequirement() {
        String week = ",\"time\":{\"range\":\"last_week\"}}";
        String extra = ",\"filters\":{\"field\":\"area\",\"op\":\"eq\",\"value\":\"华东\"}";
        String start = "{\"version\":\"semq/v1\",\"metrics\":[\"";
        for (String question : List.of("上周GMV利润率", "上周期末库存金额", "上周GMV税后", "上周GMV按城市", "上周GMV去重")) {
            boolean inventory = question.contains("库存");
            String metric = inventory ? "stock_qty" : "gmv";
            String head = start + metric + "\"";
            for (String end :
                    List.of(
                            "]",
                            "]" + extra,
                            inventory ? ",\"gmv\"]" : ",\"order_cnt\"]",
                            "],\"dimensions\":[\"province\"]")) {
                assertThat(modelled(question, head + end + week))
                        .as(question + end)
                        .isInstanceOf(ParseOutcome.Clarify.class);
            }
        }
        assertThat(modelled("上周退了多少钱", start + "gmv\"]" + week))
                .isInstanceOf(ParseOutcome.Clarify.class);
        for (String end : List.of("]" + extra, ",\"order_cnt\"]")) {
            var result =
                    (ParseOutcome.Understood) modelled("上周GMV金额", start + "gmv\"" + end + week);
            assertThat(result.source()).isEqualTo("rule");
            assertThat(result.frame().metrics()).containsExactly("gmv");
            assertThat(result.frame().filters()).isEmpty();
        }
    }

    private static String excluding(String area) {
        return ",\"filters\":{\"field\":\"area\",\"op\":\"ne\",\"value\":\"" + area + "\"}";
    }

    private void assertModel(String question, String stated, String dropped) {
        assertThat(modelled(question, stated))
                .as(question)
                .isInstanceOf(ParseOutcome.Understood.class);
        assertThat(modelled(question, dropped))
                .as(question)
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    private ParseOutcome modelled(String question, String reply) {
        return new LlmQuestionParser((system, user) -> reply, F.queries, parser)
                .parse(question, F.semantics.current(), sam);
    }
}
