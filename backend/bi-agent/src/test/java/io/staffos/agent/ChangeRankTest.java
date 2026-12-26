package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.chart.AnswerWriter;
import io.staffos.agent.chart.ChartAdvisor;
import io.staffos.agent.nlq.FrameText;
import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.QueryResult;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Rankings by change, conditions on two metrics' changes, 后 N% and 翻倍. */
class ChangeRankTest {
    private static final AgentFixture F = new AgentFixture();
    private final RuleBasedQuestionParser parser = F.rules;
    private final Scope sam = DemoModel.steward("sam");

    private QuestionFrame ask(String q) {
        return understood(parser.parse(q, F.semantics.current(), sam), q);
    }

    private ParseOutcome next(QuestionFrame previous, String q) {
        return parser.parse(q, F.semantics.current(), sam, new Turn(previous, null));
    }

    private QuestionFrame then(QuestionFrame previous, String q) {
        return understood(next(previous, q), q);
    }

    private static QuestionFrame understood(ParseOutcome o, String q) {
        assertThat(o).as(q + " " + o).isInstanceOf(ParseOutcome.Understood.class);
        return ((ParseOutcome.Understood) o).frame();
    }

    private String text(QuestionFrame f) {
        return FrameText.standalone(f, F.semantics.current());
    }

    private QueryResult run(QuestionFrame f) {
        return F.queries.execute(f.toQuery(), F.semantics.current(), sam);
    }

    private static List<Double> numbers(QueryResult r, String column) {
        return r.rows().stream().map(row -> ((Number) row.get(column)).doubleValue()).toList();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "上周GMV环比下降最多的5个省份 | 上周按省份的GMV环比下降最多前5名",
                "上周哪个省份GMV环比下降最多 | 上周按省份的GMV环比下降最多前10名",
                "上周GMV环比下降最多的十个渠道是什么 | 上周按渠道的GMV环比下降最多前10名",
                "上周GMV环比增长最快的3个省份 | 上周按省份的GMV环比增长最多前3名",
                "上周GMV环比增长但订单量下降的省份 | 上周按省份的GMV和订单数环比，GMV环比为正，订单数环比为负",
                "上周各省份GMV环比增长前5名 | 上周按省份的GMV环比增长最多前5名",
                "上周各省份GMV环比涨幅前5 | 上周按省份的GMV环比增长最多前5名",
                "上周GMV环比降幅TOP3的省份 | 上周按省份的GMV环比下降最多前3名",
                "上周GMV环比增速最高的省份 | 上周按省份的GMV环比最高前10名",
                "上周转化率环比下降最多的渠道 | 上周按渠道的支付转化率环比下降最多前10名",
                "上周GMV环比下降最多的5个省份（按变化量） | 上周按省份的GMV环比下降最多前5名（按变化量）",
                "上周GMV环比增长但订单数环比下降的渠道 | 上周按渠道的GMV和订单数环比，GMV环比为正，订单数环比为负",
                "上周GMV和订单数环比都下降的省份 | 上周按省份的GMV和订单数环比，GMV环比为负，订单数环比为负",
                "上周GMV环比增长超过5%但订单数下降的省份 | 上周按省份的GMV和订单数环比，GMV环比增长超过5%，订单数环比为负",
                "上周GMV后10%的省份 | 上周按省份的GMV后10%",
                "上周GMV环比翻倍的省份 | 上周按省份的GMV环比，GMV环比增长不低于100%",
                "上周GMV环比翻两番的省份 | 上周按省份的GMV环比，GMV环比增长不低于300%",
                "上周GMV环比腰斩的省份 | 上周按省份的GMV环比，GMV环比下降不低于50%",
                "上周退款金额环比增长超过1倍的省份 | 上周按省份的退款金额环比，退款金额环比增长超过100%",
            })
    void readsAndSaysItAgain(String question, String standalone) {
        QuestionFrame f = ask(question);
        assertThat(text(f)).isEqualTo(standalone);
        assertThat(ask(standalone).toMap()).isEqualTo(f.toMap());
        assertThat(QuestionFrame.fromMap(f.toMap())).isEqualTo(f.withUnderstood(List.of()));
        assertThat(f.expresses(f.toQuery())).isTrue();
        assertThat(QuestionFrame.fromQuery(f.toQuery(), List.of()).toMap()).isEqualTo(f.toMap());
        run(f);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上周GMV下降最多的省份",
                "上周GMV增速最高的省份",
                "上周GMV环比波动最大的省份",
                "上周GMV环比下降最少的省份",
                "上周GMV前10的省份里环比下降最多的",
                "上周GMV环比增长但同比下降的渠道",
                "上周GMV环比增长或订单数环比下降的渠道",
                "上周GMV低于10万或超过100万的省份",
                "上周GMV翻倍的省份",
                "上周转化率环比翻倍的渠道",
                "上周GMV超过订单数3倍的省份",
                "上周GMV超过10倍的省份",
            })
    void asksInsteadOfGuessing(String question) {
        assertThat(parser.parse(question, F.semantics.current(), sam))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"上周GMV环比前3名的省份", "上周GMV最高的5个省份环比"})
    void aPlainRankingBesideAComparisonStillGoesByTheMetric(String question) {
        QuestionFrame f = ask(question);
        assertThat(f.by()).isNull();
        assertThat(f.toQuery().orderBy().getFirst().field()).isEqualTo("gmv");
    }

    @Test
    void theLargestFallComesFirst() {
        QuestionFrame f = ask("上周GMV环比下降最多的5个省份");
        QueryResult r = run(f);
        List<Double> changes = numbers(r, "gmv_wow");
        assertThat(changes).isNotEmpty().allMatch(v -> v < 0).isSorted();
        String answer = new AnswerWriter().write(r, f.toQuery(), F.queries, sam, false);
        assertThat(answer)
                .contains("环比最低的是「" + r.rows().getFirst().get("province") + "」（-")
                .doesNotContain("最高");
        var chart = new ChartAdvisor().advise(r, f.toQuery());
        assertThat(chart.y()).containsExactly("gmv_wow");
        assertThat(chart.percent()).isTrue();
    }

    @Test
    void theAmountOfChangeIsTheDifferenceOfTheTwoPeriods() {
        QuestionFrame f = then(ask("上周GMV环比下降最多的5个省份"), "按变化量");
        assertThat(f.by()).isEqualTo("amount");
        assertThat(f.top()).isEqualTo(5);
        QueryResult r = run(f);
        for (Map<String, Object> row : r.rows()) {
            double gmv = ((Number) row.get("gmv")).doubleValue();
            double before = ((Number) row.get("gmv_wow_prev")).doubleValue();
            assertThat(((Number) row.get("gmv_delta")).doubleValue())
                    .isCloseTo(gmv - before, org.assertj.core.api.Assertions.within(0.01));
        }
        assertThat(numbers(r, "gmv_delta"))
                .isNotEmpty()
                .isSortedAccordingTo(Comparator.naturalOrder());
        assertThat(then(f, "按变化率").by()).isEqualTo("change");
    }

    @Test
    void followUpsKeepTheRankingUntilItNoLongerHolds() {
        QuestionFrame first = ask("上周GMV环比下降最多的5个省份");
        assertThat(text(then(first, "换成订单数"))).isEqualTo("上周按省份的订单数环比下降最多前5名");
        assertThat(text(then(first, "前3名"))).isEqualTo("上周按省份的GMV环比下降最多前3名");
        QuestionFrame plain = then(first, "不看环比");
        assertThat(plain.by()).isNull();
        assertThat(plain.top()).isNull();
    }

    @Test
    void theOtherMeasureIsOffered() {
        List<String> offered =
                new io.staffos.agent.nlq.Suggestions(F.rules)
                        .forAnswer(ask("上周GMV环比下降最多的5个省份"), F.semantics.current(), sam, x -> true);
        assertThat(offered).first().isEqualTo("按变化量");
    }

    @Test
    void theBottomPartStartsWithTheLowest() {
        QuestionFrame f = ask("上周GMV后50%的省份");
        QueryResult r = run(f);
        List<Double> bottom = numbers(r, "gmv");
        List<Double> all = numbers(run(ask("上周各省份GMV")), "gmv").stream().sorted().toList();
        assertThat(bottom).isEqualTo(all.subList(0, bottom.size()));
        assertThat(bottom.size()).isBetween(all.size() / 2, all.size() / 2 + 1);
    }

    /** 规则已读懂「哪天最低」，模型漏掉或写反排列方向时用规则的结果。 */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "|rule",
                ",\"order_by\":[{\"field\":\"gmv\",\"desc\":true}]|rule",
                ",\"order_by\":[{\"field\":\"gmv\",\"desc\":false}],\"limit\":3|rule",
                ",\"order_by\":[{\"field\":\"gmv\",\"desc\":false}]|model",
            })
    void aModelMayNotReorderThePeriods(String order, String source) {
        String reply =
                "{\"version\":\"semq/v1\",\"metrics\":[{\"metric\":\"gmv\"}],\"time\":{\"grain\":\"day\",\"range\":{\"relative\":\"last_week\"}}"
                        + (order == null ? "" : order)
                        + "}";
        var model = new LlmQuestionParser((system, user) -> reply, F.queries, F.rules);
        var out = (ParseOutcome.Understood) model.parse("上周哪天GMV最低", F.semantics.current(), sam);
        assertThat(out.source()).isEqualTo(source);
        assertThat(out.query().orderBy()).containsExactly(new SemanticQuery.OrderBy("gmv", false));
        assertThat(out.query().limit()).isNull();
    }

    @Test
    void aModelMayNotRankByTheMetricInstead() {
        String wrong =
                """
                {"version":"semq/v1","metrics":[{"metric":"gmv"}],"dimensions":[{"dimension":"province"}],
                 "time":{"range":{"relative":"last_week"},"compare":["wow"]},
                 "order_by":[{"field":"gmv","desc":false}],"limit":5}
                """;
        var model = new LlmQuestionParser((system, user) -> wrong, F.queries, F.rules);
        QuestionFrame f =
                understood(model.parse("上周GMV环比下降最多的5个省份", F.semantics.current(), sam), "");
        assertThat(f.by()).isEqualTo("change");
    }
}
