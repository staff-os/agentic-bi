package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.agent.nlq.FrameText;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Calendar dates, exclusions and limits on metrics. Today is Tuesday 2026-12-15. */
class ConditionsTest {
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

    @ParameterizedTest
    @CsvSource({
        "上上周, 2026-11-30, 2026-12-06",
        "上上个月, 2026-10-01, 2026-10-31",
        "上上季度, 2026-04-01, 2026-06-30",
        "前天, 2026-12-13, 2026-12-13",
        "大前天, 2026-12-12, 2026-12-12",
        "11月, 2026-11-01, 2026-11-30",
        "十一月份, 2026-11-01, 2026-11-30",
        "12月, 2026-12-01, 2026-12-15",
        "去年11月, 2025-11-01, 2025-11-30",
        "25年3月, 2025-03-01, 2025-03-31",
        "2026年10月, 2026-10-01, 2026-10-31",
        "2026-10, 2026-10-01, 2026-10-31",
        "11/11, 2026-11-11, 2026-11-11",
        "前三季度, 2026-01-01, 2026-09-30",
        "2025年, 2025-01-01, 2025-12-31",
        "前年, 2024-01-01, 2024-12-31",
        "11月11日, 2026-11-11, 2026-11-11",
        "12月20日, 2025-12-20, 2025-12-20",
        "12月1日到12月7日, 2026-12-01, 2026-12-07",
        "12月1日到7日, 2026-12-01, 2026-12-07",
        "12月1-7日, 2026-12-01, 2026-12-07",
        "12.1-12.7, 2026-12-01, 2026-12-07",
        "2026-11-01至2026-11-30, 2026-11-01, 2026-11-30",
        "2026/11/1~2026/11/5, 2026-11-01, 2026-11-05",
        "从11月1日到现在, 2026-11-01, 2026-12-15",
        "11月以来, 2026-11-01, 2026-12-15",
        "去年以来, 2025-01-01, 2026-12-15",
        "1到3月, 2026-01-01, 2026-03-31",
        "去年11月到今年1月, 2025-11-01, 2026-01-31",
        "11月上旬, 2026-11-01, 2026-11-10",
        "上个月15号, 2026-11-15, 2026-11-15",
        "本月1号到10号, 2026-12-01, 2026-12-10",
        "20号, 2026-11-20, 2026-11-20",
        "上半年, 2026-01-01, 2026-06-30",
        "去年下半年, 2025-07-01, 2025-12-31",
        "三季度, 2026-07-01, 2026-09-30",
        "去年Q4, 2025-10-01, 2025-12-31",
        "今年前三季度, 2026-01-01, 2026-09-30",
        "今年前5个月, 2026-01-01, 2026-05-31",
        "上周六, 2026-12-12, 2026-12-12",
        "上周末, 2026-12-12, 2026-12-13",
        "上上周三, 2026-12-02, 2026-12-02",
        "上周一到周三, 2026-12-07, 2026-12-09",
        "周五, 2026-12-11, 2026-12-11",
        "双十一, 2026-11-11, 2026-11-11",
        "去年双十二当天, 2025-12-12, 2025-12-12",
        "元旦, 2026-01-01, 2026-01-01",
    })
    void calendarPeriodsBecomeDaysAndReadBackTheSame(String words, String start, String end) {
        for (String q : List.of(words + "的GMV", words + "华东各渠道GMV", "GMV" + words)) {
            QuestionFrame f = ask(q);
            assertThat(f.dates()).as(q).isNotNull();
            assertThat(f.dates().start()).as(q).hasToString(start);
            assertThat(f.dates().end()).as(q).hasToString(end);
            assertThat(f.range()).isNull();
            readsBack(f);
        }
    }

    private void readsBack(QuestionFrame f) {
        String text = FrameText.standalone(f, F.semantics.current());
        assertThat(ask(text).toMap()).as(text).isEqualTo(f.toMap());
        assertThat(QuestionFrame.fromMap(f.toMap())).isEqualTo(f.withUnderstood(List.of()));
        assertThat(QuestionFrame.fromQuery(f.toQuery(), List.of()).toMap()).isEqualTo(f.toMap());
        assertThat(f.expresses(f.toQuery())).isTrue();
        F.queries.compile(f.toQuery(), sam);
    }

    @ParameterizedTest
    @CsvSource({
        "11月GMV环比, mom",
        "本周GMV环比, wow",
        "11月11日GMV比前一天, dod",
        "11月30日到12月6日GMV环比, wow",
        "今年双十一GMV比去年双十一, yoy",
        "今年11月GMV比去年11月, yoy",
        "三季度GMV同比, yoy",
        "11月GMV比10月涨了多少, mom",
        "11月GMV比10月, mom",
        "今年上半年GMV比去年上半年, yoy",
    })
    void datesAreComparedWithThePeriodBefore(String question, String compare) {
        assertThat(ask(question).compare()).isEqualTo(compare);
    }

    @Test
    void trendsPickAGrainThatFitsTheDays() {
        assertThat(ask("11月GMV趋势").grain()).isEqualTo("day");
        assertThat(ask("三季度GMV趋势").grain()).isEqualTo("week");
        assertThat(ask("2025年GMV趋势").grain()).isEqualTo("month");
        assertThat(ask("上周哪天GMV最高").grain()).isEqualTo("day");
        assertThat(ask("今年以来各月GMV").grain()).isEqualTo("month");
    }

    /** 列出每一期，最高或最低的在前，不能只当作趋势。 */
    @ParameterizedTest
    @CsvSource({
        "上个月GMV最高的是哪一天, day, gmv, true",
        "上周哪天GMV最低, day, gmv, false",
        "11月哪几天GMV最高, day, gmv, true",
        "11月每天GMV最高是多少, day, gmv, true",
        "近8周哪一周退款金额最低, week, refund_amount, false",
        "今年哪个月订单数最多, month, order_cnt, true",
        "今年哪个季度GMV最高, quarter, gmv, true",
        "上周GMV和订单数最高的是哪天, day, order_cnt, true",
        "上周GMV/订单数最高的是哪天, day, metric_ratio, true",
        "上周GMV同比，GMV最高的是哪天, day, gmv, true",
    })
    void theHighestPeriodComesFirst(String question, String grain, String by, boolean desc) {
        QuestionFrame f = ask(question);
        assertThat(f.grain()).isEqualTo(grain);
        assertThat(f.top()).isNull();
        assertThat(f.toQuery().orderBy()).containsExactly(new SemanticQuery.OrderBy(by, desc));
        String again = FrameText.standalone(f, F.semantics.current());
        assertThat(ask(again).toQuery()).as(again).isEqualTo(f.toQuery());
    }

    @Test
    void aTrendStaysInTimeOrder() {
        assertThat(ask("11月GMV趋势，最高多少").toQuery().orderBy()).isEmpty();
        assertThat(ask("11月每天的GMV").toQuery().orderBy()).isEmpty();
        assertThat(ask("11月每天的GMV不排名").toQuery().orderBy()).isEmpty();
        assertThat(ask("11月每天的GMV，不要排名").toQuery().orderBy()).isEmpty();
        assertThat(ask("11月哪天GMV最高，全部显示").toQuery().orderBy()).hasSize(1);
    }

    /** 直接给合计会忽略「最高」。 */
    @ParameterizedTest
    @CsvSource({
        "上周GMV最高是多少, 上周的GMV最高的是哪天",
        "上周GMV最低, 上周的GMV最低的是哪天",
        "上周GMV最高, 上周按省份的GMV前10名",
        "昨天GMV最高, 昨天按省份的GMV前10名",
        "上个月GMV最高的是哪个省, 省份",
        "上周哪个省GMV多, 省份",
    })
    void theHighestOfNothingIsAskedAbout(String question, String offered) {
        ParseOutcome o = parser.parse(question, F.semantics.current(), sam);
        assertThat(o).as(question + " " + o).isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(((ParseOutcome.Clarify) o).options())
                .extracting(ParseOutcome.Clarify.Option::value)
                .contains(offered)
                .doesNotContain("昨天的GMV最高的是哪天");
        if (offered.length() > 2) {
            ask(offered);
        }
    }

    /** 前面没有数字的「万」「亿」是一万和一亿，不是 0。 */
    @ParameterizedTest
    @CsvSource({
        "上周订单数过万的省份有哪些, 10000",
        "上周订单数破万的省份, 10000",
        "上周GMV过亿的省份, 100000000",
        "上周GMV万元以上的省份, 10000",
        "上周GMV过百万的省份, 1000000",
        "上周GMV过千万的省份, 10000000",
        "上周GMV超过一万的省份, 10000",
    })
    void aBareUnitCountsAsOne(String question, String value) {
        var limits = ask(question).thresholds();
        assertThat(limits).hasSize(1);
        assertThat(limits.getFirst().value()).isEqualByComparingTo(value);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "上周除了华东以外的GMV|area=[华东]",
                "上周除华东、华南外各渠道的GMV|area=[华东, 华南]",
                "上周不含直播和广东的GMV|channel=[直播] province=[广东]",
                "上周非直播渠道的GMV|channel=[直播]",
                "上周GMV，华南除外|area=[华南]",
                "上周GMV去掉直播|channel=[直播]",
                "上周华东以外的GMV|area=[华东]",
                "上周没有直播的GMV|channel=[直播]",
            })
    void excludedValuesAreLeftOut(String question, String excluded) {
        QuestionFrame f = ask(question);
        StringBuilder s = new StringBuilder();
        new java.util.TreeMap<>(f.excluded()).forEach((k, v) -> s.append(k + "=" + v + " "));
        assertThat(s.toString().strip()).isEqualTo(excluded);
        assertThat(f.filters()).isEmpty();
        assertThat(f.dimensions())
                .isEqualTo(question.contains("各渠道") ? List.of("channel") : List.of());
        readsBack(f);
    }

    @Test
    void aValueNextToAnExcludedOneIsStillAFilter() {
        QuestionFrame f = ask("上周华东除了上海的GMV");
        assertThat(f.filters()).isEqualTo(Map.of("area", List.of("华东")));
        assertThat(f.excluded()).isEqualTo(Map.of("province", List.of("上海")));
        readsBack(f);
        assertThat(ask("上周是不是华东GMV最高").excluded()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "上周GMV超过100万的省份|GMV超过100万",
                "上周GMV大于1,500,000的省份|GMV超过150万",
                "上周GMV超过一百五十万的省份|GMV超过150万",
                "上周GMV超过100w的省份|GMV超过100万",
                "上周GMV过1.5亿的省份|GMV超过1.5亿",
                "上周GMV不超过50万元的省份|GMV不超过50万",
                "上周GMV没有超过50万的省份|GMV不超过50万",
                "上周哪些省份GMV没过50万|GMV不超过50万",
                "上周GMV在50万以上的省份|GMV不低于50万",
                "上周各省份订单数不到500单的|订单数低于500",
                "上周GMV在50到100万之间的省份|GMV不低于50万，GMV不超过100万",
                "上周订单数在1000到2000的省份|订单数不低于1000，订单数不超过2000",
                "上周转化率低于5%的渠道|支付转化率低于5%",
                "上周GMV>=2000000的省份|GMV不低于200万",
                "上周GMV超过100万且订单数超过5000的省份|GMV超过100万，订单数超过5000",
                "近30天每天GMV超过100万的|GMV超过100万",
                "上周GMV超过100万的省份环比|GMV超过100万",
            })
    void limitsListOnlyWhatPassesThem(String question, String label) {
        QuestionFrame f = ask(question);
        assertThat(FrameText.conditions(f, F.semantics.current()))
                .filteredOn(c -> c.kind().equals("threshold"))
                .extracting(FrameText.Condition::label)
                .containsExactly(label);
        readsBack(f);
    }

    @ParameterizedTest
    @ValueSource(strings = {"过去3个月各省份GMV", "上周GMV超过100万了吗", "近30天以来各省份GMV", "上周GMV前5名省份"})
    void countsAndPeriodsAreNotLimits(String question) {
        assertThat(ask(question).thresholds()).isEmpty();
    }

    @Test
    void aLimitIsAppliedToTheResult() {
        var rows = F.queries.execute(ask("上周各省份GMV").toQuery(), sam).rows();
        List<Double> all =
                rows.stream().map(r -> ((Number) r.get("gmv")).doubleValue()).sorted().toList();
        long middle = Math.round(all.get(all.size() / 2));
        var some = F.queries.execute(ask("上周GMV超过" + middle + "的省份").toQuery(), sam).rows();
        assertThat(some)
                .hasSize((int) all.stream().filter(v -> v > middle).count())
                .hasSizeLessThan(all.size())
                .allMatch(r -> ((Number) r.get("gmv")).doubleValue() > middle);
    }

    @Test
    void followUpsKeepChangeAndDropConditions() {
        QuestionFrame base = ask("11月除了直播以外各大区GMV超过10万的");
        QuestionFrame orders = then(base, "换成订单数");
        assertThat(orders.excluded()).isEqualTo(base.excluded());
        assertThat(orders.dates()).isEqualTo(base.dates());
        assertThat(orders.thresholds()).isEmpty();
        assertThat(then(base, "那上周呢").dates()).isNull();
        assertThat(then(base, "换成10月").excluded()).isEqualTo(base.excluded());
        assertThat(then(base, "那直播呢").filters()).isEqualTo(Map.of("channel", List.of("直播")));
        assertThat(then(base, "那直播呢").excluded()).isEmpty();
        assertThat(then(base, "再排除线下").excluded())
                .isEqualTo(Map.of("channel", List.of("直播", "线下")));
        assertThat(then(base, "只看超过20万的").thresholds()).hasSize(1).isNotEqualTo(base.thresholds());
        assertThat(then(base, "不按大区拆分").thresholds()).isEmpty();
        QuestionFrame two = ask("上周华东和华南的GMV");
        assertThat(then(two, "去掉华东").filters()).isEqualTo(Map.of("area", List.of("华南")));
        QuestionFrame one = then(ask("上周华东的GMV"), "去掉华东");
        assertThat(one.filters()).isEmpty();
        assertThat(one.excluded()).isEmpty();
        for (FrameText.Condition c : FrameText.conditions(base, F.semantics.current())) {
            if (c.remove() != null) {
                assertThat(FrameText.conditions(then(base, c.remove()), F.semantics.current()))
                        .as(c.remove())
                        .extracting(FrameText.Condition::label)
                        .doesNotContain(c.label());
            }
        }
    }

    @Test
    void valuesPutSideBySideAreNotAddedUp() {
        assertThat(ask("上周华东和华南GMV对比").dimensions()).containsExactly("area");
        assertThat(ask("上周华东比华南GMV高多少").dimensions()).containsExactly("area");
        assertThat(ask("上周华东和华南的GMV").dimensions()).isEmpty();
        assertThat(ask("上周华东和华南的GMV和去年同期对比").dimensions()).isEmpty();
    }

    @Test
    void rankingsFollowTheMetricNextToThem() {
        QuestionFrame f = ask("上周单量前三且GMV超过50万的省份");
        assertThat(f.metrics()).containsExactly("order_cnt", "gmv");
        assertThat(f.top()).isEqualTo(3);
        readsBack(f);
        QuestionFrame most = ask("上周成交额最高的3个省份");
        assertThat(most.top()).isEqualTo(3);
        assertThat(most.ascending()).isFalse();
        assertThat(ask("上周成交额最少的两个渠道").ascending()).isTrue();
        assertThat(ask("上周GMV排名第一的省份").top()).isEqualTo(1);
        assertThat(ask("前三季度GMV").top()).isNull();
    }

    @Test
    void aNewPeriodBringsItsOwnComparison() {
        QuestionFrame wow = ask("上周GMV环比");
        assertThat(then(wow, "那11月呢").compare()).isEqualTo("mom");
        assertThat(then(wow, "那三季度呢").compare()).isEqualTo("pop");
        assertThat(then(ask("上周GMV同比"), "那三季度呢").compare()).isEqualTo("yoy");
        assertThat(then(ask("11月GMV"), "看环比").compare()).isEqualTo("mom");
    }

    @Test
    void withoutAMatchTheAnswerSaysSo() {
        Map<String, Object> answer = last("上周GMV超过100亿的省份", EventType.ANSWER);
        assertThat((String) answer.get("text")).contains("没有符合数值条件的数据");
    }

    @Test
    void analysisPlansTakeExclusionsAndDatesButNotLimits() {
        assertThat(last("为什么11月华东GMV下滑了", EventType.PLAN_PROPOSED).get("understood"))
                .asString()
                .contains("2026年11月");
        assertThat((String) last("为什么国庆期间GMV下滑了", EventType.CLARIFICATION).get("question"))
                .contains("国庆");
        assertThat(last("为什么上周除了华东以外GMV下滑了", EventType.PLAN_PROPOSED).get("understood"))
                .asString()
                .contains("大区：不含华东");
        assertThat((String) last("为什么上周GMV超过100万的省份下滑了", EventType.ERROR).get("message"))
                .contains("归因分析还不能按指标大小筛选");
    }

    /** The questions an alert message offers under 分析原因, see {@code AlertRunner.question}. */
    @ParameterizedTest
    @CsvSource({
        "昨天, 下滑了", "昨天, 偏低", "上周, 上涨了", "上周, 偏低", "上周, 偏高", "上月, 下滑了", "上月, 偏高",
    })
    void alertQuestionsStartAnAnalysis(String period, String way) {
        for (String who : List.of("华东", "")) {
            Map<String, Object> plan =
                    last("为什么" + period + who + "GMV" + way, EventType.PLAN_PROPOSED);
            assertThat(plan.get("understood")).asString().contains("GMV", who);
        }
    }

    private Map<String, Object> last(String question, String type) {
        String session = F.agent.createSession(sam, "条件").id();
        F.agent.ask(session, question, sam);
        var found = F.events.after(session, 0).stream().filter(e -> e.type().equals(type)).toList();
        assertThat(found).as(question + " " + F.events.after(session, 0)).isNotEmpty();
        return found.getLast().payload();
    }
}
