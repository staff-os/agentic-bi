package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.staffos.agent.chart.AnswerWriter;
import io.staffos.agent.chart.ChartAdvisor;
import io.staffos.agent.nlq.FrameText;
import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.agent.route.IntentRouter;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery.Derived;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** One metric divided by another: how it is asked, what cannot be divided, and the figures. */
class RatioTest {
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

    @ParameterizedTest
    @CsvSource({
        "上周退款金额占GMV的比例, 上周的退款金额除以GMV",
        "上周退款金额占GMV比例, 上周的退款金额除以GMV",
        "上周退款金额占上周GMV的多少, 上周的退款金额除以GMV",
        "上个月退款金额除以GMV是多少, 上个月的退款金额除以GMV",
        "上周退款金额/GMV, 上周的退款金额除以GMV",
        "上周退款金额 / GMV, 上周的退款金额除以GMV",
        "上周GMV÷订单数, 上周的GMV除以订单数",
        "上周GMV比上订单数, 上周的GMV除以订单数",
        "上周GMV / 总订单数, 上周的GMV除以订单数",
        "上周退款金额除以上周GMV, 上周的退款金额除以GMV",
        "退款金额除以上周GMV, 上周的退款金额除以GMV",
        "上周GMV与订单数之比, 上周的GMV除以订单数",
        "上周GMV除以订单数的比值, 上周的GMV除以订单数",
        "上周GMV除以订单数是多少元, 上周的GMV除以订单数",
        "上周退款金额除以全国GMV, 上周的退款金额除以GMV",
        "上周GMV和订单数的比值, 上周的GMV除以订单数",
        "上周退款金额和GMV的比例, 上周的退款金额除以GMV",
        "上周GMV与订单数的商, 上周的GMV除以订单数",
        "上周GMV和退款金额相除, 上周的GMV除以退款金额",
        "上周各渠道GMV/订单数, 上周按渠道的GMV除以订单数",
        "上周各渠道退款金额占GMV的比例, 上周按渠道的退款金额除以GMV",
        "上周GMV/订单数最高的渠道, 上周按渠道的GMV除以订单数前10名",
        "上周各省份退款金额占GMV比例前3名, 上周按省份的退款金额除以GMV前3名",
        "上周GMV除以订单数最低的两个渠道, 上周按渠道的GMV除以订单数后2名",
        "上周退款金额占GMV超过5%的省份, 上周按省份的退款金额除以GMV超过5%",
        "上周GMV除以订单数低于200的省份, 上周按省份的GMV除以订单数低于200",
        "上周GMV超过100万的省份退款金额占GMV的比例, 上周按省份的退款金额除以GMV，GMV超过100万",
        "近8周GMV除以订单数趋势, 近8周的GMV除以订单数周趋势",
        "近8周各渠道退款金额占GMV比例超过5%趋势, 近8周按渠道的退款金额除以GMV周趋势，退款金额除以GMV超过5%",
        "上周华东退款金额除以GMV, 上周华东的退款金额除以GMV",
        "上周GMV除以期末库存, 上周的GMV除以期末库存",
        "上周退款金额占GMV的比例环比, 上周的退款金额除以GMV环比",
        "上周退款金额占GMV的比例比上上周高多少, 上周的退款金额除以GMV环比",
        "上周退款金额除以GMV同比, 上周的退款金额除以GMV同比",
        "近30天各渠道GMV除以订单数环比, 近30天按渠道的GMV除以订单数环比",
        "上周退款金额除以GMV环比下降的省份, 上周按省份的退款金额除以GMV环比，退款金额除以GMV环比为负",
        "上周退款金额占GMV的比例环比上升超过1个百分点的渠道, 上周按渠道的退款金额除以GMV环比，退款金额除以GMV环比增长超过1个百分点",
        "上周GMV除以订单数环比下降超过10%的渠道, 上周按渠道的GMV除以订单数环比，GMV除以订单数环比下降超过10%",
        "上周退款金额占GMV的比例环比上升最多的3个省份, 上周按省份的退款金额除以GMV环比增长最多前3名",
        "上周GMV除以订单数环比下降最多的渠道, 上周按渠道的GMV除以订单数环比下降最多前10名",
    })
    void aRatioReadsBackToTheSameFrame(String question, String standalone) {
        QuestionFrame f = ask(question);
        assertThat(text(f)).isEqualTo(standalone);
        assertThat(ask(standalone).toMap()).isEqualTo(f.toMap());
        assertThat(QuestionFrame.fromMap(f.toMap())).isEqualTo(f.withUnderstood(List.of()));
        assertThat(f.expresses(f.toQuery())).isTrue();
        assertThat(QuestionFrame.fromQuery(f.toQuery(), List.of()).toMap()).isEqualTo(f.toMap());
        assertThat(f.derived()).hasSize(1);
        run(f);
    }

    /** The two metrics must cover the same data, and nothing in the question may be dropped. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            textBlock =
                    """
                    上周GMV占订单数的比例 | 单位不同 | 上周的GMV除以订单数
                    上周退款金额占GMV比例环比上升超过5%的渠道 | 百分点 | 上周退款金额占GMV比例环比上升超过5个百分点的渠道
                    近8周退款金额除以GMV环比趋势 | 整段时间 | 近8周的退款金额除以GMV环比
                    上周退款金额除以华东GMV | 华东 | 上周的退款金额
                    上周退款金额占华东GMV的比例 | 华东 | 上周的退款金额
                    上周华东退款金额除以华南GMV | 华南 | 上周华东的退款金额
                    上周华东退款金额占全部GMV的比例 | 全部 | 上周华东的退款金额
                    上周各渠道退款金额除以总GMV | 总 | 上周按渠道的退款金额
                    上周支付转化率除以GMV | 「支付转化率」本身是比率 | 上周的支付转化率和GMV
                    上周GMV除以支付转化率 | 「支付转化率」本身是比率 | 上周的GMV和支付转化率
                    上周GMV前五的省份退款金额除以GMV | 排名 | 上周按省份的退款金额除以GMV
                    上周退款金额占GMV比例高于平均值的省份 | 高于平均值 | 上周退款金额占GMV比例的省份
                    """)
    void whatCannotBeDividedIsExplained(String question, String says, String first) {
        ParseOutcome o = parser.parse(question, F.semantics.current(), sam);
        assertThat(o).as(question + " " + o).isInstanceOf(ParseOutcome.Clarify.class);
        var c = (ParseOutcome.Clarify) o;
        assertThat(c.question()).contains(says);
        assertThat(c.questions(question).getFirst()).isEqualTo(first);
        c.questions(question).forEach(q -> run(ask(q)));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上周退款金额除以上个月GMV",
                "上周退款金额除以平均GMV",
                "上周GMV/订单数/退款金额",
                "上周GMV/订单数/GMV",
                "上周(GMV-退款金额)/GMV",
                "上周GMV减去退款金额除以GMV",
                "上周1-退款金额/GMV",
                "上周退款金额/GMV*100",
                "上周退款金额除以GMV乘以100",
                "上周退款金额除以GMV的两倍",
                "上周日均退款金额除以GMV",
                "上周直播GMV/全部GMV",
                "上周退款金额占新客GMV的比例",
                "上周GMV和退款金额除以订单数",
            })
    void otherArithmeticIsNeverHalfAnswered(String question) {
        ParseOutcome o = parser.parse(question, F.semantics.current(), sam);
        assertThat(o).as(question + " " + o).isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void followUpsKeepOrLeaveTheRatio() {
        QuestionFrame gmv = ask("上周各渠道GMV");
        QuestionFrame ratio = then(gmv, "除以订单数呢");
        assertThat(text(ratio)).isEqualTo(text(gmv).replace("GMV", "GMV除以订单数"));
        assertThat(text(then(ask("上周GMV"), "/订单数"))).isEqualTo("上周的GMV除以订单数");
        assertThat(text(then(ask("上周退款金额"), "占GMV的比例呢"))).isEqualTo("上周的退款金额除以GMV");

        QuestionFrame week = ask("上周各渠道退款金额占GMV的比例");
        assertThat(text(then(week, "那华南呢"))).isEqualTo("上周华南按渠道的退款金额除以GMV");
        assertThat(text(then(week, "按省份拆开"))).isEqualTo("上周按省份的退款金额除以GMV");
        assertThat(text(then(week, "只看超过5%的"))).isEqualTo("上周按渠道的退款金额除以GMV超过5%");
        assertThat(text(then(week, "前2名"))).isEqualTo("上周按渠道的退款金额除以GMV前2名");
        assertThat(text(then(week, "不看比例"))).isEqualTo("上周按渠道的退款金额和GMV");
        assertThat(text(then(week, "换成订单数"))).isEqualTo("上周按渠道的订单数");
        assertThat(text(then(week, "换成GMV和订单数"))).isEqualTo("上周按渠道的GMV和订单数");
        assertThat(text(then(week, "看环比"))).isEqualTo("上周按渠道的退款金额除以GMV环比");
        QuestionFrame moved = ask("上周退款金额占GMV的比例环比上升最多的3个省份");
        assertThat(text(then(moved, "前5名"))).isEqualTo("上周按省份的退款金额除以GMV环比增长最多前5名");
        assertThat(text(then(moved, "换成订单数"))).isEqualTo("上周按省份的订单数环比增长最多前3名");
        assertThat(next(ask("上周GMV除以订单数环比下降最多的渠道"), "按变化量"))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(text(then(ask("上周GMV环比"), "除以订单数呢"))).isEqualTo("上周的GMV除以订单数环比");
        // 上一轮已经有两个指标时，说不清除哪一个。
        assertThat(next(ask("上周GMV和退款金额"), "除以订单数呢")).isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void theFiguresAreDividedAfterTotalling() {
        QueryResult r = run(ask("上周各省份退款金额占GMV的比例"));
        assertThat(r.rows()).isNotEmpty();
        double last = Double.MAX_VALUE;
        for (Map<String, Object> row : r.rows()) {
            double value = ((Number) row.get("metric_ratio")).doubleValue();
            double refund = ((Number) row.get("refund_amount")).doubleValue();
            double gmv = ((Number) row.get("gmv")).doubleValue();
            assertThat(value).isCloseTo(refund / gmv, within(1e-9));
            assertThat(value).isLessThanOrEqualTo(last);
            last = value;
        }
        var column =
                r.columns().stream()
                        .filter(c -> c.name().equals("metric_ratio"))
                        .findFirst()
                        .orElseThrow();
        assertThat(column.label()).isEqualTo("退款金额/GMV");
        assertThat(column.format()).isEqualTo("percent");
        assertThat(new ChartAdvisor().advise(r).y()).containsExactly("metric_ratio");
        assertThat(new AnswerWriter().write(r)).contains("退款金额/GMV最高的是「");
    }

    @Test
    void differentUnitsAreShownAndLowestIsNotCalledHighest() {
        QuestionFrame f = ask("上周GMV除以订单数最低的两个渠道");
        QueryResult r = run(f);
        var column =
                r.columns().stream()
                        .filter(c -> c.name().equals("metric_ratio"))
                        .findFirst()
                        .orElseThrow();
        assertThat(column.label()).isEqualTo("GMV/订单数（元/单）");
        assertThat(column.format()).isEqualTo("number");
        assertThat(new AnswerWriter().write(r, f.toQuery(), F.queries, sam, false))
                .contains("最低的是「");
        assertThat(new AnswerWriter().write(run(ask("上周GMV除以订单数"))))
                .startsWith("GMV ")
                .contains("，订单数 ", "，GMV/订单数（元/单） ");
    }

    @Test
    void anEmptyDenominatorIsExplained() {
        QueryResult r = run(ask("上周退款金额占GMV的比例"));
        Map<String, Object> row = new java.util.LinkedHashMap<>(r.rows().getFirst());
        row.put("gmv", 0);
        row.put("metric_ratio", null);
        QueryResult empty =
                new QueryResult(
                        r.status(),
                        r.columns(),
                        List.of(row),
                        null,
                        1,
                        false,
                        r.resultId(),
                        r.lineage(),
                        r.warnings(),
                        false,
                        r.sql(),
                        r.freshness(),
                        r.quality(),
                        r.executedAt());
        assertThat(new AnswerWriter().write(empty)).isEqualTo("退款金额/GMV 无法计算：分母为 0，或者其中一个指标没有数据。");
    }

    @Test
    void theCalculationIsMarkedAsTemporary() {
        var o = (ParseOutcome.Understood) parser.parse("上周退款金额占GMV的比例", F.semantics.current(), sam);
        assertThat(o.frame().understood()).contains("计算：退款金额除以GMV（临时计算）");
        assertThat(FrameText.conditions(o.frame(), F.semantics.current()))
                .contains(new FrameText.Condition("calc", "退款金额除以GMV", "不看比例"));
    }

    /** 点掉条件时发出的话不含指标名，也必须当作取数，否则会被当成闲聊。 */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "上周华东各渠道退款金额除以GMV超过5%",
                "上周各渠道GMV占比",
                "上周各大区日均GMV",
                "上周各渠道GMV环比",
                "上周除了华东各省份GMV前3名"
            })
    void takingAConditionAwayIsADataRequest(String q) {
        assertThat(FrameText.conditions(ask(q), F.semantics.current()))
                .map(FrameText.Condition::remove)
                .filteredOn(java.util.Objects::nonNull)
                .isNotEmpty()
                .allMatch(IntentRouter::dataCue);
    }

    @Test
    void aPublishedMetricWithTheSameFormulaIsUsedInstead() {
        SemanticModel model = withRefundRate("refund_amount / gmv");
        for (String q : List.of("上周各渠道退款金额占GMV的比例", "上周各渠道退款金额除以GMV", "上周各渠道退款金额占GMV的比例环比")) {
            QuestionFrame f = understood(parser.parse(q, model, sam), q);
            assertThat(f.metrics()).as(q).containsExactly("refund_rate");
            assertThat(f.calc()).as(q).isNull();
        }
        QuestionFrame limited = understood(parser.parse("上周退款金额占GMV超过5%的省份", model, sam), "超过5%");
        assertThat(limited.metrics()).containsExactly("refund_rate");
        assertThat(limited.thresholds()).hasSize(1);
        assertThat(limited.thresholds().getFirst().metric()).isEqualTo("refund_rate");
        // 颠倒的比例不是同一个指标。
        QuestionFrame reversed = understood(parser.parse("上周GMV除以退款金额", model, sam), "GMV除以退款金额");
        assertThat(reversed.metrics()).containsExactly("gmv", "refund_amount");
        SemanticModel other = withRefundRate("refund_amount / gmv * 100");
        assertThat(understood(parser.parse("上周退款金额除以GMV", other, sam), "x").metrics())
                .containsExactly("refund_amount", "gmv");
    }

    private static SemanticModel withRefundRate(String expression) {
        SemanticModel m = F.semantics.current();
        Metric rate =
                new Metric(
                        "refund_rate",
                        "退款率",
                        List.of(),
                        "退款金额 / GMV",
                        "trade",
                        MetricType.COMPOSITE,
                        "%",
                        "percent",
                        Polarity.LOWER_BETTER,
                        "refund_rate@v1",
                        "trade-data-team",
                        List.of("refund_amount", "gmv"),
                        null);
        MetricCaliber caliber =
                new MetricCaliber(
                        "refund_rate@v1",
                        "refund_rate",
                        1,
                        "",
                        null,
                        null,
                        null,
                        List.of(),
                        "",
                        Additivity.NON_ADDITIVE,
                        "默认口径",
                        null,
                        null,
                        CaliberStatus.ACTIVE,
                        "trade-data-team",
                        expression,
                        null,
                        null,
                        null);
        return m.toBuilder().version(m.version()).putMetric(rate).putCaliber(caliber).build();
    }

    @Test
    void aModelCannotSwapOrReplaceTheRatio() {
        String head = "{\"version\":\"semq/v1\",\"metrics\":";
        String tail = ",\"time\":{\"range\":\"last_week\"}}";
        String swapped =
                head
                        + "[\"gmv\",\"refund_amount\"],\"derived\":[{\"name\":\"metric_ratio\","
                        + "\"expr\":\"ratio(gmv, refund_amount)\"}]"
                        + tail;
        for (String answer : List.of(swapped, head + "[\"refund_amount\",\"gmv\"]" + tail)) {
            var llm = new LlmQuestionParser((system, user) -> answer, F.queries, parser);
            QuestionFrame f =
                    understood(llm.parse("上周退款金额占GMV的比例", F.semantics.current(), sam), answer);
            assertThat(f.derived())
                    .containsExactly(new Derived("metric_ratio", "ratio(refund_amount, gmv)"));
        }
    }

    @Test
    void theEngineRefusesToDivideRates() {
        var q =
                F.queries
                        .parser()
                        .parse(
                                "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\",\"pay_cvr\"],\"derived\":[{\"name\":\"metric_ratio\",\"expr\":\"ratio(gmv,"
                                    + " pay_cvr)\"}],\"time\":{\"range\":\"last_week\"}}");
        assertThatThrownBy(() -> F.queries.execute(q, F.semantics.current(), sam))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("支付转化率");
    }
}
