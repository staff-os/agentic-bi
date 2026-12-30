package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.ConditionalQueries;
import io.staffos.agent.nlq.MultilingualQueries;
import io.staffos.agent.nlq.MultilingualQueries.Mode;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.result.QualityLookup;
import io.staffos.query.time.HolidayCalendar;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.SemanticModel;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ConditionalQueriesTest {
    private static final AgentFixture F = new AgentFixture();
    private static final Scope USER = DemoModel.steward("sam");
    private static final SemanticModel MODEL = seed(F);

    private static SemanticModel seed(AgentFixture fixture) {
        return fixture.semantics.update(b -> {
            BusinessMeasuresTest.add(b, "records_total", "业务记录数", "条", "dt", AggFunction.COUNT);
            BusinessMeasuresTest.add(b, "volume", "运营数量", "件", "order_cnt", AggFunction.SUM);
            BusinessMeasuresTest.add(b, "delivery", "运费", "元", "refund_amount", AggFunction.SUM);
            return b;
        });
    }

    private static ParseOutcome.Understood parse(String text) {
        assertThat(ConditionalQueries.route(text)).as(text).isTrue();
        var result = ConditionalQueries.parse(text, MODEL, USER, Turn.NEW, F.queries, Mode.ACTIVE);
        assertThat(result).as(text).isInstanceOf(ParseOutcome.Understood.class);
        var answer = (ParseOutcome.Understood) result;
        var restored = QuestionFrame.fromMap(answer.frame().toMap());
        assertThat(restored).isNotNull();
        assertThat(restored.toQuery()).isEqualTo(answer.query());
        return answer;
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上月单笔运营数量大于100件的运费合计",
                "上个月运费合计，单条运营数量超过100件",
                "Show delivery last month where volume > 100",
                "上月运费 where volume > 100"
            })
    void bindsRawMeasureWithoutChangingTheRequestedOutput(String text) {
        var result = parse(text);
        var q = result.query();
        assertThat(q.filters()).isEqualTo(FilterNode.leaf("order_cnt", "gt", 100L));
        assertThat(q.having()).isNull();
        assertThat(q.metrics()).extracting("metric").containsExactly("delivery");
        F.queries.execute(q, USER);
    }

    @Test
    void aThirdLocaleUsesTheSameConditionalPlanWithoutDroppingModifiers() {
        var expected =
                parse(
                                "last month delivery by channel where volume >= 100 and area in"
                                        + " (east,south) having sum(delivery) > 90")
                        .query();
        var text =
                "Afficher delivery par channel le mois dernier où volume au moins 100 et area dans"
                        + " (east,south) ayant somme(delivery) supérieur à 90";
        var actual = parse(text).query();
        assertThat(actual).isEqualTo(expected);
        assertThat(F.queries.execute(actual, USER).rows())
                .isEqualTo(F.queries.execute(expected, USER).rows());
        assertThat(
                        ConditionalQueries.parse(
                                "ne pas " + text, MODEL, USER, Turn.NEW, F.queries, Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(
                        ConditionalQueries.parse(
                                text + " et inconnu",
                                MODEL,
                                USER,
                                Turn.NEW,
                                F.queries,
                                Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void independentSqlChecksRowsGroupsAndMembers() throws Exception {
        var text =
                "Last month delivery by channel where volume >= 100 and area in (east, south) and"
                        + " channel != live having sum(delivery) > 100";
        var result = parse(text);
        var q = result.query();
        assertThat(q.filters().leaves())
                .containsExactlyInAnyOrder(
                        FilterNode.leaf("order_cnt", "gte", 100L),
                        FilterNode.leaf("channel", "ne", "直播"),
                        FilterNode.leaf("area", "in", List.of("华东", "华南")));
        assertThat(q.having()).isEqualTo(FilterNode.leaf("delivery", "gt", 100L));
        var rows = F.queries.execute(q, USER).rows();
        assertThat(rows).isNotEmpty();
        try (var c = F.warehouse.getConnection();
                var stmt = c.createStatement();
                var expected =
                        stmt.executeQuery(
                                """
                                select channel,sum(refund_amount) from fct_trade_di f join dim_region d on f.region_code=d.region_code
                                where dt between '2026-11-01' and '2026-11-30' and order_cnt>=100
                                and area in ('华东','华南') and channel<>'直播'
                                group by channel having sum(refund_amount)>100
                                """)) {
            int size = 0;
            while (expected.next()) {
                var channel = expected.getString(1);
                var row =
                        rows.stream()
                                .filter(r -> channel.equals(r.get("channel")))
                                .findFirst()
                                .orElseThrow();
                assertThat(new BigDecimal(row.get("delivery").toString()))
                        .isEqualByComparingTo(expected.getBigDecimal(2));
                size++;
            }
            assertThat(rows).hasSize(size);
        }
    }

    @Test
    void separatesPostAggregationAndDailyGroup() {
        var grouped = parse("上月按渠道统计运费，只保留合计超过2万元").query();
        assertThat(grouped.filters()).isNull();
        assertThat(grouped.having()).isEqualTo(FilterNode.leaf("delivery", "gt", 20000L));
        var mixed = parse("上周每天运费合计，限定大区为华东、华南，排除渠道为直播").query();
        assertThat(mixed.time().grain()).isEqualTo("day");
        assertThat(mixed.filters().leaves())
                .containsExactlyInAnyOrder(
                        FilterNode.leaf("area", "in", List.of("华东", "华南")),
                        FilterNode.leaf("channel", "ne", "直播"));
        assertThat(F.queries.execute(mixed, USER).rows()).hasSize(7);
        var subset =
                parse("weekly delivery last month where channel not in ('live','search')").query();
        assertThat(subset.filters())
                .isEqualTo(FilterNode.leaf("channel", "not_in", List.of("直播", "搜索")));
        assertThat(subset.time().grain()).isEqualTo("week");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上月按渠道统计运费，运营数量超过100件",
                "上月单笔运营数量超过100元的运费合计",
                "上月按渠道统计运费，单笔运营数量大于100件且单笔运营数量不超过100件",
                "上月运费合计，单笔虚构指标超过2个",
                "上月单笔运营数量超过100件的跨库运费合计",
                "上月按渠道统计运费，汇总后运营数量超过2件",
                "Last month delivery by channel where volume > 0 and unsupported",
                "last week delivery where area in (east, south) and area not in (east)",
                "Last month delivery by channel where volume > 5 or area = east",
                "last month delivery by area where channel in (live, live)",
                "last month delivery by area where channel in (live, unknown)",
                "last month delivery by area where unknown in (live,offline)",
                "last month delivery by area where volume >= 2 usd",
                "Last month delivery where volume > 100 having sum(delivery)>5",
                "last week delivery and GMV where volume > 0",
                "Explain last month delivery where volume > 10, do not query"
            })
    void rejectsUnprovenOrContradictoryConditions(String text) {
        var response =
                ConditionalQueries.parse(text, MODEL, USER, Turn.NEW, F.queries, Mode.ACTIVE);
        assertThat(response).as(text).isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void checksEveryMemberWithCurrentUserOnlyAfterSyntaxIsComplete() {
        var fetches = new AtomicInteger();
        var fixture =
                new AgentFixture(
                        null, HolidayCalendar.NONE, QualityLookup.NONE, fetches::incrementAndGet);
        var model = seed(fixture);
        var query = "Last week delivery where area in (east,south) and volume > 2";
        var east = DemoModel.analyst("east", "华东");
        assertThat(
                        ConditionalQueries.parse(
                                query, model, east, Turn.NEW, fixture.queries, Mode.OFF))
                .isNull();
        ConditionalQueries.parse(query, model, east, Turn.NEW, fixture.queries, Mode.SHADOW);
        ConditionalQueries.parse(
                query + " and not understood", model, east, Turn.NEW, fixture.queries, Mode.ACTIVE);
        assertThat(fetches.get()).isZero();
        assertThat(
                        ConditionalQueries.parse(
                                query, model, east, Turn.NEW, fixture.queries, Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(fetches.get()).isPositive();
        assertThat(
                        ConditionalQueries.parse(
                                query, model, USER, Turn.NEW, fixture.queries, Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Understood.class);
    }

    @Test
    void ordinaryQuestionsKeepTheirExistingRoutes() {
        for (var text :
                List.of(
                        "上月每天运费",
                        "上月按日看GMV",
                        "上月排除华东的GMV",
                        "上月订单数量同比超过20%",
                        "GMV by area last week YoY",
                        "Show daily delivery last week",
                        "last week delivery excluding east")) {
            assertThat(ConditionalQueries.route(text)).as(text).isFalse();
        }
        assertThat(ConditionalQueries.required("上月按区域看金额，单笔金额不得超过15元")).isTrue();
        assertThat(ConditionalQueries.required("Last week delivery where volume not understood"))
                .isFalse();
    }

    @Test
    void resolvesOnlyExplicitRowCountsAndReorderedGroups() {
        var grouped = parse("上月按渠道统计单笔运营数量超过100件的运费合计").query();
        var english = parse("last month delivery where volume > 100 by channel").query();
        assertThat(grouped).isEqualTo(english);
        var count = parse("上月单笔运营数量至少5件的记录有多少条").query();
        assertThat(count.metrics()).extracting("metric").containsExactly("records_total");
        assertThat(count.filters()).isEqualTo(FilterNode.leaf("order_cnt", "gte", 5L));
        var same = parse("How many records last month where volume >= 5").query();
        assertThat(same).isEqualTo(count);
        F.queries.execute(same, USER);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上月按渠道看运费，合计超过2300元的有哪些",
                "上月按渠道统计运费，运费合计超过2300元的是哪些",
                "上月各渠道的运费，汇总后超过2300元的渠道有哪些",
                "上月按渠道看运费，只保留总和超过2300元的渠道"
            })
    void matchesOnlyTheDeclaredGroupsInPostfixedQuestions(String text) {
        var q = parse(text).query();
        assertThat(q.dimensions()).extracting("dimension").containsExactly("channel");
        assertThat(q.filters()).isNull();
        assertThat(q.having()).isEqualTo(FilterNode.leaf("delivery", "gt", 2300L));
        assertThat(F.queries.execute(q, USER).rows())
                .isEqualTo(
                        F.queries
                                .execute(
                                        parse(
                                                        "last month delivery by channel having"
                                                                + " sum(delivery) > 2300")
                                                .query(),
                                        USER)
                                .rows());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上周单条运费不低于320元的记录中，运费合计多少",
                "上周每笔运费至少320元的明细里，运费总和是多少",
                "上周在单行运费大于等于320元的记录当中，汇总运费"
            })
    void retainsRowRestrictionWhenTheOutputRepeatsThatMeasure(String text) throws Exception {
        var q = parse(text).query();
        assertThat(q.metrics()).extracting("metric").containsExactly("delivery");
        assertThat(q.having()).isNull();
        assertThat(q.filters()).isEqualTo(FilterNode.leaf("refund_amount", "gte", 320L));
        var actual = F.queries.execute(q, USER).rows().getFirst().get("delivery");
        try (var c = F.warehouse.getConnection();
                var stmt = c.createStatement();
                var expected =
                        stmt.executeQuery(
                                """
                                select sum(refund_amount) from fct_trade_di
                                where dt between '2026-12-07' and '2026-12-13' and refund_amount>=320
                                """)) {
            assertThat(expected.next()).isTrue();
            assertThat(new BigDecimal(actual.toString()))
                    .isEqualByComparingTo(expected.getBigDecimal(1));
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上周按渠道统计运费，合计大于2300元的大区有哪些",
                "上周运费合计，合计超过2300元的有哪些",
                "上周按渠道统计运费，单笔运费超过2300元的有哪些",
                "上周单笔运费大于320元的加急记录中，运费合计多少",
                "上周单笔运费大于320件的记录里，运费合计多少"
            })
    void rejectsPostfixWhenItsScopeOrUnitWouldChange(String text) {
        assertThat(ConditionalQueries.parse(text, MODEL, USER, Turn.NEW, F.queries, Mode.ACTIVE))
                .as(text)
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上周各渠道的运费合计超过1700元的有哪些",
                "上周每个渠道运费总和超过1700元的渠道有哪些",
                "上周按渠道看运费总计超过1700元",
                "上周哪些渠道的运费合计超过1700元",
                "上周运费合计超过1700元的渠道有哪些"
            })
    void bindsACompleteGroupedThresholdWithoutAnyComma(String text) {
        var answer = parse(text).query();
        var explicit = parse("上周按渠道看运费，合计超过1700元").query();
        assertThat(answer).isEqualTo(explicit);
        assertThat(answer.filters()).isNull();
        assertThat(answer.having()).isEqualTo(FilterNode.leaf("delivery", "gt", 1700L));
        assertThat(F.queries.execute(answer, USER).rows()).isNotEmpty();
    }

    @Test
    void leavesSortedQuestionsAloneAndNeverConvertsRowsOrUnknownGroups() {
        assertThat(ConditionalQueries.route("上月按大区汇总运费合计超过2万元并降序排列")).isFalse();
        assertThat(ConditionalQueries.route("本周运费合计超过2万元的前五名渠道")).isFalse();
        for (String text :
                List.of(
                        "上周各渠道的运费合计超过1700元的大区有哪些",
                        "上周各渠道的单笔运费合计超过1700元的有哪些",
                        "上周各渠道的运费合计超过1700件的有哪些",
                        "上周运费合计超过1700元的有哪些",
                        "上周各未知维度运费合计低于3000元的有哪些")) {
            assertThat(
                            ConditionalQueries.parse(
                                    text, MODEL, USER, Turn.NEW, F.queries, Mode.ACTIVE))
                    .as(text)
                    .isInstanceOf(ParseOutcome.Clarify.class);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上月运营数量超过100件的记录中，运费一共多少元",
                "运营数量超过100件的明细里，昨天运费合计多少元",
                "只统计单笔运营数量超过100件的记录，昨天运费合计多少",
                "本月运营数量超过100件的明细中运费总共多少元"
            })
    void linksPostfixRowsToTheAuthorizedOutput(String text) {
        var q = parse(text).query();
        assertThat(q.filters()).isEqualTo(FilterNode.leaf("order_cnt", "gt", 100L));
        assertThat(q.having()).isNull();
        assertThat(q.metrics()).extracting("metric").containsExactly("delivery");
    }

    @Test
    void sameFieldInTheRowAndTheOutputIsStillTwoSeparateBindings() {
        var q = parse("只统计单笔运费大于20元的记录，昨天运费合计多少").query();
        assertThat(q.filters()).isEqualTo(FilterNode.leaf("refund_amount", "gt", 20L));
        assertThat(q.metrics()).extracting("metric").containsExactly("delivery");
        assertThat(q.time().range().relative()).isEqualTo("yesterday");
    }

    @Test
    void aDeclaredCompositeGrainCanIdentifyRowsButNotDistinctSubjects() {
        var original = MODEL.dataset("ds_trade").orElseThrow();
        var indexed =
                new io.staffos.semantic.model.Dataset(
                        original.key(),
                        "运输行程明细",
                        original.domain(),
                        original.type(),
                        "库区编号 × 行程号",
                        original.dataSource(),
                        original.baseTable(),
                        original.baseAlias(),
                        original.joins(),
                        original.timeField(),
                        original.freshnessSla(),
                        original.fields(),
                        null,
                        null,
                        List.of());
        var model = MODEL.toBuilder().putDataset(indexed).build();
        var question = "上周运营数量超过100件的单行程运费合计";
        var result =
                ConditionalQueries.parse(question, model, USER, Turn.NEW, F.queries, Mode.ACTIVE);
        assertThat(result).isInstanceOf(ParseOutcome.Understood.class);
        var q = ((ParseOutcome.Understood) result).query();
        assertThat(q.filters()).isEqualTo(FilterNode.leaf("order_cnt", "gt", 100L));
        assertThat(q.metrics()).extracting("metric").containsExactly("delivery");
        assertThat(
                        ConditionalQueries.parse(
                                question, MODEL, USER, Turn.NEW, F.queries, Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(
                        ConditionalQueries.parse(
                                question.replace("单行程", "单库区"),
                                model,
                                USER,
                                Turn.NEW,
                                F.queries,
                                Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上周运营数量超过100件的记录中，运费一共多少万元",
                "上周运营数量合计超过100件的记录中，运费合计多少元",
                "上周运营数量超过100元的记录中，运费合计",
                "上周运营数量超过100件的加急记录中，运费合计",
                "上周运营数量超过100件的记录中，未认证订单的运费合计",
                "上周运营数量超过100件的记录中，运费平均多少元"
            })
    void unboundConditionsAndOutputScalesStopBeforeQuery(String text) {
        assertThat(ConditionalQueries.parse(text, MODEL, USER, Turn.NEW, F.queries, Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上月只看搜索、直播，且单笔运营数量至少12件，运费加总",
                "上月只看搜索、直播的单笔运营数量至少12件的记录中，运费加总",
                "上月只看搜索、直播且单笔运营数量至少12件的运费加总",
                "上月限定渠道为搜索、直播，并且单笔运营数量大于等于12件，运费总计",
                "只看直播、搜索，昨天按大区看运费，单次运营数量不少于12件"
            })
    void prefixMembersRemainConstrainedByTheRowPredicate(String text) {
        var q = parse(text).query();
        assertThat(q.metrics()).extracting("metric").containsExactly("delivery");
        var set =
                q.filters().leaves().stream()
                        .filter(v -> v.field().equals("channel"))
                        .findFirst()
                        .orElseThrow();
        assertThat(set.op()).isEqualTo("in");
        assertThat((List<?>) set.value())
                .extracting(Object::toString)
                .containsExactlyInAnyOrder("搜索", "直播");
        assertThat(q.filters().leaves()).contains(FilterNode.leaf("order_cnt", "gte", 12L));
        assertThat(q.having()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"排除渠道为搜索，昨天按大区看作业时长，单次作业时长不少于12分钟", "昨日不含渠道为搜索，按大区看作业时长，单次作业时长至少12分钟"})
    void exclusionBeforeGroupDoesNotMaskTheDurationLimit(String text) {
        var builder = MODEL.toBuilder();
        BusinessMeasuresTest.add(
                builder, "elapsed", "作业时长", "分钟", "visit_user_cnt", AggFunction.SUM);
        var model = builder.build();
        var result = ConditionalQueries.parse(text, model, USER, Turn.NEW, F.queries, Mode.ACTIVE);
        assertThat(result).isInstanceOf(ParseOutcome.Understood.class);
        var q = ((ParseOutcome.Understood) result).query();
        assertThat(q.filters().leaves())
                .containsExactlyInAnyOrder(
                        FilterNode.leaf("channel", "ne", "搜索"),
                        FilterNode.leaf("visit_user_cnt", "gte", 12L));
        assertThat(q.dimensions()).extracting("dimension").containsExactly("area");
        assertThat(q.having()).isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上周只看华东、直播，且单笔运营数量超过30件，运费加总",
                "上周只看搜索、未知班别，且单笔运营数量超过30件，运费加总",
                "上周只看搜索、搜索，且单笔运营数量超过30件，运费加总",
                "上周只看搜索、直播，或单笔运营数量超过30件，运费加总",
                "上周只看搜索、直播的所有单笔运营数量超过30件，运费加总",
                "排除渠道为搜索，昨天按大区看运费，单次运费不少于12分钟",
                "排除渠道不为搜索，昨天按大区看运营数量，单次运营数量不少于12件"
            })
    void neverDropAnUnresolvedMemberExclusionOrRowScope(String text) {
        assertThat(ConditionalQueries.parse(text, MODEL, USER, Turn.NEW, F.queries, Mode.ACTIVE))
                .as(text)
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void aPeriodEditMustKeepMemberSetsAndBothFilterStages() {
        var first =
                parse(
                        "last month delivery by channel where volume >= 100 and area in"
                                + " (east,south) having sum(delivery) > 90");
        var turn = new Turn(QuestionFrame.fromMap(first.frame().toMap()), null);
        var next =
                MultilingualQueries.parse(
                        "what about last week", MODEL, USER, turn, F.queries, Mode.ACTIVE);
        assertThat(next).isInstanceOf(ParseOutcome.Understood.class);
        var answer = (ParseOutcome.Understood) next;
        assertThat(answer.followUp()).isNotNull();
        assertThat(answer.query().time().range().relative()).isEqualTo("last_week");
        assertThat(answer.query().filters()).isEqualTo(first.query().filters());
        assertThat(answer.query().having()).isEqualTo(first.query().having());
        assertThat(answer.frame().extra().rows()).isEqualTo(first.frame().extra().rows());
        assertThat(answer.query().dimensions()).isEqualTo(first.query().dimensions());
        F.queries.execute(answer.query(), USER);
        for (var question :
                List.of(
                        "last week by area",
                        "what about last week excluding east",
                        "same unknown period",
                        "what about last week and yesterday")) {
            assertThat(
                            MultilingualQueries.parse(
                                    question, MODEL, USER, turn, F.queries, Mode.ACTIVE))
                    .as(question)
                    .isInstanceOf(ParseOutcome.Clarify.class);
        }
    }

    @Test
    void quotedTermsInAListCannotActAsDatesClausesOrMetrics() {
        var d =
                MODEL.dimension("area")
                        .orElseThrow()
                        .withValueAlias("华东", "Meridian, Yesterday")
                        .withValueAlias("华南", "Volume and Delivery");
        var model = MODEL.toBuilder().putDimension(d).build();
        String text =
                "last month delivery where volume >= 100 and area in (\"Meridian, Yesterday\","
                        + " «Volume and Delivery»)";
        var next = ConditionalQueries.parse(text, model, USER, Turn.NEW, F.queries, Mode.ACTIVE);
        assertThat(next).isInstanceOf(ParseOutcome.Understood.class);
        var answer = (ParseOutcome.Understood) next;
        assertThat(answer.query().filters())
                .isEqualTo(
                        parse("last month delivery where volume >= 100 and area in (east,south)")
                                .query()
                                .filters());
        assertThat(answer.query().time().range().relative()).isEqualTo("last_month");
        F.queries.execute(answer.query(), USER);
        assertThat(
                        ConditionalQueries.parse(
                                text.replace("«Volume and Delivery»", "east"),
                                model,
                                USER,
                                Turn.NEW,
                                F.queries,
                                Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }
}
