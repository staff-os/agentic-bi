package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.agent.nlq.FrameText;
import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery.Derived;
import io.staffos.query.result.QueryResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Shares, daily averages, limits on changes, averages and ranks, and quarters. */
class CalculationsTest {
    private static final AgentFixture F = new AgentFixture();
    private final RuleBasedQuestionParser parser = F.rules;
    private final Scope sam = DemoModel.steward("sam");

    private QuestionFrame ask(String q) {
        return understood(parser.parse(q, F.semantics.current(), sam), q);
    }

    private QuestionFrame then(QuestionFrame previous, String q) {
        return understood(parser.parse(q, F.semantics.current(), sam, new Turn(previous, null)), q);
    }

    private static QuestionFrame understood(ParseOutcome o, String q) {
        assertThat(o).as(q + " " + o).isInstanceOf(ParseOutcome.Understood.class);
        return ((ParseOutcome.Understood) o).frame();
    }

    private ParseOutcome.Clarify asked(String q) {
        ParseOutcome o = parser.parse(q, F.semantics.current(), sam);
        assertThat(o).as(q + " " + o).isInstanceOf(ParseOutcome.Clarify.class);
        return (ParseOutcome.Clarify) o;
    }

    private String text(QuestionFrame f) {
        return FrameText.standalone(f, F.semantics.current());
    }

    @ParameterizedTest
    @CsvSource({
        "上周各渠道GMV占比, 上周按渠道的GMV占比",
        "上周GMV各渠道的占比是多少, 上周按渠道的GMV占比",
        "本月华东各省份的GMV比重, 本月华东按省份的GMV占比",
        "上周GMV占比超过30%的渠道, 上周按渠道的GMV占比超过30%",
        "近8周各渠道GMV占比趋势, 近8周按渠道的GMV占比周趋势",
        "上周各渠道GMV占比和环比, 上周按渠道的GMV环比和占比",
        "上周各渠道GMV占比环比, 上周按渠道的GMV环比和占比",
        "上个月各大区订单数占比同比, 上个月按大区的订单数同比和占比",
        "近30天各渠道GMV占比的环比变化, 近30天按渠道的GMV环比和占比",
        "上周各渠道GMV占比降了多少, 上周按渠道的GMV环比和占比",
        "上周GMV占比环比下降超过1个百分点的渠道, 上周按渠道的GMV环比和占比，GMV占比环比下降超过1个百分点",
        "上周GMV占比环比上升的渠道, 上周按渠道的GMV环比和占比，GMV占比环比为正",
        "哪些渠道上周GMV占比环比下降了, 上周按渠道的GMV环比和占比，GMV占比环比为负",
        "上周GMV占比超过30%且环比下降的渠道, 上周按渠道的GMV环比和占比，GMV占比超过30%，GMV环比为负",
        "上周GMV占比环比上升最多的3个省份, 上周按省份的GMV占比环比增长最多前3名",
        "上周GMV占比同比降幅最大的渠道, 上周按渠道的GMV占比同比下降最多前10名",
        "近8周各渠道GMV占比变化趋势, 近8周按渠道的GMV占比周趋势",
        "上周日均订单数, 上周的日均订单数",
        "上周平均每天的GMV, 上周的日均GMV",
        "上周日均GMV超过10万的省份, 上周按省份的日均GMV超过10万",
        "上周GMV高于平均值的省份, 上周按省份的GMV高于平均值",
        "上周GMV在平均值以上的省份, 上周按省份的GMV不低于平均值",
        "上周GMV排名前20%的省份, 上周按省份的GMV前20%",
        "上周GMV前30%的省份环比, 上周按省份的GMV环比，GMV前30%",
        "上周GMV环比下降超过10%的省份, 上周按省份的GMV环比，GMV环比下降超过10%",
        "上周环比下降10%以上的省份GMV, 上周按省份的GMV环比，GMV环比下降不低于10%",
        "上周GMV环比超过10%的省份, 上周按省份的GMV环比，GMV环比增长超过10%",
        "上周GMV同比增速低于5%的省份, 上周按省份的GMV同比，GMV同比低于5%",
        "上周GMV环比下降不到5%的省份, 上周按省份的GMV环比，GMV环比为负，GMV环比超过-5%",
        "上周GMV环比增长超过5%但低于50%的省份, 上周按省份的GMV环比，GMV环比增长超过5%，GMV环比低于50%",
        "上周GMV比上上周下降超过5%的省份, 上周按省份的GMV环比，GMV环比下降超过5%",
        "上周哪些省份GMV环比下降了, 上周按省份的GMV环比，GMV环比为负",
        "上周各省份GMV环比下降, 上周按省份的GMV环比",
        "上周GMV超过100万且环比下降超过5%的省份, 上周按省份的GMV环比，GMV超过100万，GMV环比下降超过5%",
        "上周转化率环比下降超过1个百分点的渠道, 上周按渠道的支付转化率环比，支付转化率环比下降超过1个百分点",
        "今年各季度GMV, 今年的GMV季度趋势",
        "今年哪个季度GMV最高, 今年的GMV最高的是哪个季度",
        "本季度GMV趋势, 本季度的GMV周趋势",
        "上周各省份GMV环比增速, 上周按省份的GMV环比",
        "上周GMV环比负增长的渠道, 上周按渠道的GMV环比，GMV环比为负",
        "上周GMV环比正增长的省份, 上周按省份的GMV环比，GMV环比为正",
        "上周GMV环比下降且低于平均值的省份, 上周按省份的GMV环比，GMV环比为负，GMV低于平均值",
        "上周GMV高于平均值且环比下降的省份, 上周按省份的GMV环比，GMV高于平均值，GMV环比为负",
        "上周GMV比前一周少了5%以上的省份, 上周按省份的GMV环比，GMV环比下降不低于5%",
        "上周GMV环比增长20个点以上的渠道, 上周按渠道的GMV环比，GMV环比增长不低于20%",
        "上周各渠道GMV占多少, 上周按渠道的GMV占比",
        "上周占比超过两成的渠道GMV, 上周按渠道的GMV占比超过20%",
        "上周各省份日均GMV占比, 上周按省份的GMV占比",
        "平均一天GMV有多少上周, 上周的日均GMV",
        "上周GMV比平均值高的省份, 上周按省份的GMV高于平均值",
        "上周GMV超过各省平均的省份, 上周按省份的GMV高于平均值",
        "分季度看今年各大区GMV, 今年按大区的GMV季度趋势",
        "上周GMV下降了吗, 上周的GMV环比",
    })
    void readsAndSaysItAgain(String question, String standalone) {
        QuestionFrame f = ask(question);
        assertThat(text(f)).isEqualTo(standalone);
        assertThat(ask(standalone).toMap()).isEqualTo(f.toMap());
        assertThat(QuestionFrame.fromMap(f.toMap())).isEqualTo(f.withUnderstood(List.of()));
        assertThat(f.expresses(f.toQuery())).isTrue();
        assertThat(QuestionFrame.fromQuery(f.toQuery(), List.of()).toMap()).isEqualTo(f.toMap());
        F.queries.execute(f.toQuery(), F.semantics.current(), sam);
    }

    @ParameterizedTest
    @CsvSource({
        "上周各渠道GMV占比的变化, 上周各渠道GMV占比环比",
        "今年上季度各渠道GMV占比的变化, 今年上季度各渠道GMV占比同比",
        "上周GMV占比下降的渠道, 上周GMV占比环比下降的渠道",
        "上周GMV占比环比下降超过5%的渠道, 上周GMV占比环比下降超过5个百分点的渠道",
        "近8周各渠道GMV占比环比趋势, 近8周按渠道的GMV环比和占比",
        "上周各渠道转化率占比环比, 上周按渠道的支付转化率环比",
        "上周直播占GMV的比例, 上周按渠道的GMV占比",
        "上周各大区各渠道GMV占比, 上周按大区的GMV占比",
        "上周各渠道转化率占比, 上周按渠道的支付转化率",
        "近8周日均GMV趋势, 近8周的日均GMV",
        "上周日均GMV环比, 上周的日均GMV",
        "上周日均期末库存, 上周的期末库存",
        "上周GMV下降的省份, 上周GMV环比下降的省份",
        "上周GMV增长超过10%的省份, 上周GMV环比增长超过10%的省份",
        "本季度GMV增长超过10%的省份, 本季度GMV同比增长超过10%的省份",
        "上周GMV环比没有下降的省份, 上周GMV环比的省份",
        "上周GMV波动超过10%的省份, 上周GMV的省份",
        "上周GMV环比下降超过5%且同比增长的省份, 上周GMV同比增长的省份",
        "上周转化率环比下降超过1%的渠道, 上周转化率环比下降超过1个百分点的渠道",
        "上周GMV高于行业平均值的省份, 上周GMV的省份",
        "上周GMV超过平均值1.5倍的省份, 上周GMV的省份",
        "上周转化率高于平均值的渠道, 上周按渠道的支付转化率",
        "上周各渠道的GMV，只算新客, 上周各渠道的GMV",
        "上周GMV是多少，企业客户的, 上周GMV是多少",
        "上周各渠道GMV仅限自营, 上周各渠道GMV",
        "上周GMV按渠道，B2B业务, 上周GMV按渠道，业务",
        "直播占上周GMV多少, 上周按渠道的GMV占比",
        "上周GMV（不含退款）, 上周GMV",
        "上周GMV环比下降百分之十以上的省份, 上周GMV环比的省份",
    })
    void asksWhenItCannotBeCalculated(String question, String first) {
        List<String> offered = asked(question).questions(question);
        assertThat(offered.getFirst()).isEqualTo(first);
        offered.forEach(this::ask);
    }

    @ParameterizedTest
    @ValueSource(strings = {"上周各省份GMV，老板开会要用，谢谢", "上周GMV高不高", "上周各渠道GMV怎么样啊急"})
    void smallTalkAfterTheMetricIsNotACondition(String question) {
        assertThat(ask(question).metrics()).containsExactly("gmv");
    }

    @Test
    void followUpsKeepACalculationOnlyWhileItMakesSense() {
        QuestionFrame share = then(ask("上周各渠道GMV"), "看占比");
        assertThat(share.derived()).containsExactly(new Derived("gmv_share", "share(gmv)"));
        assertThat(text(then(share, "换成订单数"))).isEqualTo("上周按渠道的订单数占比");
        assertThat(text(then(share, "超过20%的"))).isEqualTo("上周按渠道的GMV占比超过20%");
        assertThat(text(then(then(share, "超过20%的"), "不看占比"))).isEqualTo("上周按渠道的GMV");
        assertThat(then(share, "只看直播").calc()).isNull();
        assertThat(then(share, "换成转化率").calc()).isNull();
        assertThat(text(then(share, "看日均"))).isEqualTo("上周按渠道的日均GMV");
        assertThat(text(then(then(share, "看日均"), "看环比"))).isEqualTo("上周按渠道的GMV环比");
    }

    @Test
    void followUpsMoveALimitOnAChangeToTheNewPeriod() {
        QuestionFrame down = ask("上周GMV环比下降超过5%的渠道");
        assertThat(down.toQuery().having().field()).isEqualTo("gmv_wow");
        QuestionFrame month = then(down, "换成上个月");
        assertThat(month.toQuery().having().field()).isEqualTo("gmv_mom");
        assertThat(then(month, "不对比").thresholds()).isEmpty();
        assertThat(text(then(ask("上周各渠道GMV环比"), "只看下降超过5%的"))).isEqualTo(text(down));
    }

    @Test
    void answersShowTheCalculation() {
        Map<String, Object> share = last("上周各渠道GMV占比", EventType.ANSWER);
        assertThat((String) share.get("text")).contains("GMV占比最高的是", "%");
        assertThat(share.get("chart")).asString().contains("gmv_share", "percent=true");
        assertThat(share.get("conditions")).asString().contains("占比", "不看占比");
        double sum =
                ((QueryResult) share.get("result"))
                        .rows().stream()
                                .mapToDouble(r -> ((Number) r.get("gmv_share")).doubleValue())
                                .sum();
        assertThat(sum).isCloseTo(1, org.assertj.core.api.Assertions.within(1e-9));

        assertThat((String) last("上周日均订单数", EventType.ANSWER).get("text"))
                .contains("订单数 ", "日均订单数 ");
        assertThat((String) last("上周GMV环比增长超过300%的省份", EventType.ANSWER).get("text"))
                .contains("没有符合数值条件的数据");
    }

    @Test
    void answersSayHowSharesMoved() {
        Map<String, Object> share = last("上周各渠道GMV占比环比", EventType.ANSWER);
        assertThat((String) share.get("text"))
                .contains("GMV占比最高的是", "GMV占比 周环比 上升最多的是「", "下降最多的是「", "个百分点");
        Map<String, Object> top = last("上周GMV占比环比下降最多的2个渠道", EventType.ANSWER);
        assertThat((String) top.get("text")).contains("GMV占比 周环比最低的是「", "-", "个百分点");
        assertThat(top.get("chart")).asString().contains("gmv_share_wow_diff", "percent=true");
        assertThat(top.get("conditions")).asString().contains("占比环比下降最多前2名（按百分点）");
        assertThat((String) last("上周GMV除以订单数环比", EventType.ANSWER).get("text"))
                .containsPattern("GMV/订单数 周环比 [+-][0-9.]+%");
        assertThat(last("上周GMV环比下降最多的3个省份（按变化量）", EventType.ANSWER).get("chart"))
                .asString()
                .contains("gmv_delta");
    }

    @Test
    void choosingGroupsByChangeIsAQueryButWhyIsAnAnalysis() {
        last("上周GMV环比下滑超过5%的省份", EventType.ANSWER);
        last("上周GMV环比上涨的渠道", EventType.ANSWER);
        last("为什么上周华东GMV下滑超过5%", EventType.PLAN_PROPOSED);
        assertThat((String) last("诊断上周各渠道GMV占比", EventType.ERROR).get("message")).contains("占比");
    }

    @Test
    void aModelCannotDropTheCalculationOrTheLimit() {
        String head = "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"],";
        String share = "\"derived\":[{\"name\":\"gmv_share\",\"expr\":\"share(gmv)\"}],";
        String byChannel = "\"dimensions\":[\"channel\"],\"time\":{\"range\":\"last_week\"}}";
        assertThat(modelled("上周各渠道GMV占比", head + share + byChannel).source()).isEqualTo("model");
        ParseOutcome.Understood dropped = modelled("上周各渠道GMV占比", head + byChannel);
        assertThat(dropped.source()).isNotEqualTo("model");
        assertThat(dropped.frame().calc()).isEqualTo("share");

        String wow =
                "\"dimensions\":[\"province\"],\"time\":{\"range\":\"last_week\",\"compare\":\"wow\"}";
        String limit = ",\"having\":{\"field\":\"gmv_wow\",\"op\":\"lt\",\"value\":-0.05}}";
        String question = "上周GMV环比下降超过5%的省份";
        assertThat(modelled(question, head + wow + limit).source()).isEqualTo("model");
        assertThat(modelled(question, head + wow + "}").frame().thresholds()).hasSize(1);
    }

    private ParseOutcome.Understood modelled(String question, String reply) {
        return (ParseOutcome.Understood)
                new LlmQuestionParser((system, user) -> reply, F.queries, parser)
                        .parse(question, F.semantics.current(), sam);
    }

    private Map<String, Object> last(String question, String type) {
        String session = F.agent.createSession(sam, "计算").id();
        F.agent.ask(session, question, sam);
        var found = F.events.after(session, 0).stream().filter(e -> e.type().equals(type)).toList();
        assertThat(found).as(question + " " + F.events.after(session, 0)).isNotEmpty();
        return found.getLast().payload();
    }
}
