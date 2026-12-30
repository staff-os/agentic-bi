package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.MultilingualQueries;
import io.staffos.agent.nlq.MultilingualQueries.Mode;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.result.QualityLookup;
import io.staffos.query.time.HolidayCalendar;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.PhysicalTable;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MultilingualQueriesTest {
    private static final Scope USER = DemoModel.steward("sam");
    private static final AgentFixture F = new AgentFixture();
    private static final SemanticModel MODEL = F.semantics.current(USER);

    private static ParseOutcome.Understood read(String text) {
        return read(text, MODEL, Turn.NEW);
    }

    private static ParseOutcome.Understood read(String text, SemanticModel model, Turn turn) {
        assertThat(MultilingualQueries.route(text)).as(text).isTrue();
        var outcome = MultilingualQueries.parse(text, model, USER, turn, F.queries, Mode.ACTIVE);
        assertThat(outcome).as(text).isInstanceOf(ParseOutcome.Understood.class);
        return (ParseOutcome.Understood) outcome;
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "GMV by area last month",
                "Show me the GMV by 大区 for last month",
                "上月 by area 看成交额",
                "上个月 GMV by 大区",
                "上月GMV by 大区",
                "ＧＭＶ　ｂｙ　ａｒｅａ　ｌａｓｔ　ｍｏｎｔｈ",
                "GMV por area el mes pasado",
                "Afficher le GMV par area le mois dernier",
                "Montrez-moi le GMV par 大区 le mois dernier",
                "先月のarea別GMV"
            })
    void samePublishedMeaning(String question) {
        var q = read(question).query();
        assertThat(q.metrics()).extracting("metric").containsExactly("gmv");
        assertThat(q.dimensions()).extracting("dimension").containsExactly("area");
        assertThat(q.time().range().relative()).isEqualTo("last_month");
        var expected = (ParseOutcome.Understood) F.rules.parse("上月各大区的成交额", MODEL, USER);
        assertThat(F.queries.execute(q, USER).rows())
                .isEqualTo(F.queries.execute(expected.query(), USER).rows());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Explain GMV by area last month, do not run a query",
                "do not query GMV last week",
                "no ejecutar GMV por area el mes pasado",
                "Ne pas afficher le GMV par area hier",
                "Montrez le GMV par area hier sauf une zone absente",
                "GMV par channel hier et la semaine dernière",
                "GMV par area entre 2026-02-30 et 2026-03-10",
                "GMV par area hier pour les nouveaux contrats",
                "先月のGMVを説明して",
                "上周GMV by area 不要取数",
                "GMV by unknown last week",
                "GMV by area last week only new business",
                "GMV and missing metric last week",
                "GMV by channel where area = east or area = south last week",
                "GMV by channel last month last week",
                "top 0 GMV by area last week",
                "GMV by area where channel = invisible last week",
                "top 3 per area by GMV last week",
                "GMV by area from 2026-11-31 to 2026-12-05",
                "GMV by area last month except unknown",
                "stock qty and GMV last month"
            })
    void rejectsUnprovenRequirements(String text) {
        assertThat(MultilingualQueries.parse(text, MODEL, USER, Turn.NEW, F.queries, Mode.ACTIVE))
                .as(text)
                .isNotInstanceOf(ParseOutcome.Understood.class);
    }

    @Test
    void localNounFormsKeepEveryModifierAndRejectSameLabelTwice() {
        var revenue = MODEL.metric("gmv").orElseThrow().withSynonym("admission fee");
        var model = MODEL.toBuilder().putMetric(revenue).build();
        var q =
                read("Show admission fees by areas the day before yesterday", model, Turn.NEW)
                        .query();
        assertThat(q.time().range().start()).isEqualTo(F.queries.today().minusDays(2));
        assertThat(q.dimensions()).extracting("dimension").containsExactly("area");
        assertThat(read("昨天按大区看 admission fees", model, Turn.NEW).query().metrics())
                .extracting("metric")
                .containsExactly("gmv");
        var second = MODEL.metric("refund_amount").orElseThrow().withSynonym("admission fees");
        var ambiguous = model.toBuilder().putMetric(second).build();
        assertThat(
                        MultilingualQueries.parse(
                                "admission fees yesterday",
                                ambiguous,
                                USER,
                                Turn.NEW,
                                F.queries,
                                Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(
                        MultilingualQueries.parse(
                                "fees yesterday", model, USER, Turn.NEW, F.queries, Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void oneMoreLanguageBindsTheSamePublishedNamesAndKeepsItsScope() {
        var first = read("Montrez le GMV par channel hier sauf east");
        assertThat(first.query())
                .isEqualTo(read("Show GMV by channel yesterday except east").query());
        var next = read("Et pour la semaine dernière ?", MODEL, new Turn(first.frame(), null));
        assertThat(next.query().filters()).isEqualTo(first.query().filters());
        assertThat(next.query().dimensions()).isEqualTo(first.query().dimensions());
        assertThat(next.query().time().range().relative()).isEqualTo("last_week");
        assertThat(read("Afficher le GMV par jour les 7 derniers jours").query())
                .isEqualTo(read("Show GMV daily last 7 days").query());
        assertThat(read("Afficher GMV du 2026-03-02 au 2026-03-11").query())
                .isEqualTo(read("Show GMV from 2026-03-02 to 2026-03-11").query());
        assertThat(read("GMV par channel hier par ordre croissant").query())
                .isEqualTo(read("GMV by channel yesterday ascending").query());
    }

    @Test
    void calendarDaysCannotTriggerBareRollingWindows() {
        for (String text : List.of("3月2日至3月8日成交额", "12月1日销售额", "5月2号到5月3日商店数量")) {
            assertThat(MultilingualQueries.route(text)).as(text).isFalse();
        }
        assertThat(read("過去7日 GMV").query().time().range().n()).isEqualTo(7);
        assertThat(read("7日間 GMV").query().time().range().n()).isEqualTo(7);
    }

    @Test
    void grainMustNotConsumeTheBeginningOfAPublishedDimension() {
        var d = MODEL.dimension("area").orElseThrow();
        var model =
                MODEL.toBuilder()
                        .putDimension(
                                new Dimension(
                                        d.key(),
                                        d.name(),
                                        List.of("天线类型"),
                                        d.domain(),
                                        d.type(),
                                        d.parent(),
                                        d.values()))
                        .build();
        var q = read("yesterday 按天线类型分组查询 GMV", model, Turn.NEW).query();
        assertThat(q).isEqualTo(read("GMV by area yesterday").query());
        assertThat(read("Show GMV daily last 7 days", model, Turn.NEW).query().time().grain())
                .isEqualTo("day");
    }

    @Test
    void aGroupClauseCanPrecedeTheRequestWithoutDroppingOtherWords() {
        var a = read("昨天按 area 分组查询 GMV").query();
        assertThat(a).isEqualTo(read("GMV by area yesterday").query());
        assertThat(
                        MultilingualQueries.parse(
                                "昨天按 area 分组查询 未核实的 GMV",
                                MODEL,
                                USER,
                                Turn.NEW,
                                F.queries,
                                Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void retainsLegacyChineseAndNeverDropsAdditionalOperations() {
        for (var legacy : List.of("上月 GMV", "上周GMV同比", "昨天按渠道看 GMV 排前五", "你好")) {
            assertThat(MultilingualQueries.route(legacy)).as(legacy).isFalse();
        }
        var dual = read("show GMV and refund amount by area last month").query();
        assertThat(dual.metrics()).extracting("metric").containsExactly("gmv", "refund_amount");
        assertThat(dual.dimensions()).extracting("dimension").containsExactly("area");
        var ratio = read("refund amount divided by GMV by area last month").query();
        assertThat(ratio.derived()).extracting("expr").containsExactly("ratio(refund_amount, gmv)");
        var exact = read("show GMV from 2026-10-03 to 2026-10-09 by area").query();
        assertThat(exact.time().range().start()).hasToString("2026-10-03");
        assertThat(exact.time().range().end()).hasToString("2026-10-09");
        var date = read("show daily GMV last week").query();
        assertThat(date.time().grain()).isEqualTo("day");
        var undo =
                MultilingualQueries.parse(
                        "what about last month?",
                        MODEL,
                        USER,
                        new Turn(null, null, true),
                        F.queries,
                        Mode.ACTIVE);
        assertThat(undo).isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void keepsTenantOwnershipSeparateAndPreservesExplicitFollowupConditions() {
        var restricted =
                MODEL.toBuilder()
                        .own(SemanticModel.Owned.METRIC, "gmv", "different-tenant")
                        .build();
        assertThat(MultilingualQueries.recall("GMV by channel", restricted, USER)).isEmpty();
        assertThat(
                        MultilingualQueries.parse(
                                "GMV by channel last month",
                                restricted,
                                USER,
                                Turn.NEW,
                                F.queries,
                                Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
        var question = read("top 3 GMV by channel last month where area = east");
        var prior = new Turn(question.frame(), null);
        var updated = read("what about GMV last week?", MODEL, prior);
        assertThat(updated.query().filters()).isEqualTo(question.query().filters());
        assertThat(updated.query().limit()).isEqualTo(3);
        assertThat(
                        MultilingualQueries.parse(
                                "remove top 2", MODEL, USER, prior, F.queries, Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(read("上月按channel看成交额").query().dimensions())
                .extracting("dimension")
                .containsExactly("channel");
    }

    @Test
    void usesOnlyPublishedTermsAndKeepsTies() {
        var metric = MODEL.metric("gmv").orElseThrow().withSynonym("sales value");
        var other = MODEL.metric("order_cnt").orElseThrow().withSynonym("sales value");
        var tie = MODEL.toBuilder().putMetric(metric).putMetric(other).build();
        assertThat(MultilingualQueries.recall("sales value last week", tie, USER))
                .containsExactlyInAnyOrder("gmv", "order_cnt");
        assertThat(
                        MultilingualQueries.parse(
                                "sales value last week",
                                tie,
                                USER,
                                Turn.NEW,
                                F.queries,
                                Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(MultilingualQueries.recall("presales values last month", tie, USER)).isEmpty();
        assertThat(MultilingualQueries.recall("stock_qty", tie, DemoModel.analyst("anon", "华东")))
                .isEmpty();
        assertThat(
                        MultilingualQueries.parse(
                                "GMV by region last month",
                                MODEL,
                                USER,
                                Turn.NEW,
                                F.queries,
                                Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
        var d = MODEL.dimension("area").orElseThrow();
        var changed =
                MODEL.toBuilder()
                        .putMetric(metric)
                        .putDimension(
                                new Dimension(
                                        d.key(),
                                        d.name(),
                                        List.of("region", "región", "地域"),
                                        d.domain(),
                                        d.type(),
                                        d.parent(),
                                        d.values()))
                        .build();
        assertThat(read("Sales value by region last month", changed, Turn.NEW).query())
                .isEqualTo(read("先月の地域別GMV", changed, Turn.NEW).query());
    }

    @Test
    void comparesRankAndExcludedMemberWhileRetainingEdits() {
        var first = read("top 2 GMV by channel last month excluding area = east");
        var q = first.query();
        assertThat(q.limit()).isEqualTo(2);
        assertThat(q.orderBy()).containsExactly(new SemanticQuery.OrderBy("gmv", true));
        assertThat(q.filters()).isEqualTo(FilterNode.leaf("area", "ne", "华东"));
        var updated = read("what about last week?", MODEL, new Turn(first.frame(), null));
        assertThat(updated.followUp()).isNotNull();
        assertThat(updated.query().filters()).isEqualTo(q.filters());
        assertThat(updated.query().orderBy()).isEqualTo(q.orderBy());
        assertThat(updated.query().time().range().relative()).isEqualTo("last_week");
        var clear = read("show all, keep the order", MODEL, new Turn(updated.frame(), null));
        assertThat(clear.query().orderBy()).isEqualTo(q.orderBy());
        assertThat(clear.query().limit()).isNull();
        var compare = read("GMV by channel last month YoY").query();
        assertThat(compare.time().compare()).containsExactly("yoy");
        var rolling = read("GMV by channel last 7 days vs previous period").query();
        assertThat(rolling.time().compare()).containsExactly("pop");
        assertThat(rolling.time().range().n()).isEqualTo(7);
        assertThat(rolling.limit()).isNull();
    }

    @Test
    void checksMembersUnderCurrentUserAndNeverProbesInShadow() {
        var count = new AtomicInteger();
        var fixture =
                new AgentFixture(
                        null, HolidayCalendar.NONE, QualityLookup.NONE, count::incrementAndGet);
        var text = "Show GMV last week where area = south";
        var east = DemoModel.analyst("east", "华东");
        assertThat(
                        MultilingualQueries.parse(
                                text, MODEL, east, Turn.NEW, fixture.queries, Mode.OFF))
                .isNull();
        MultilingualQueries.parse(text, MODEL, east, Turn.NEW, fixture.queries, Mode.SHADOW);
        MultilingualQueries.parse(
                "Explain GMV last week where area = south",
                MODEL,
                east,
                Turn.NEW,
                fixture.queries,
                Mode.ACTIVE);
        assertThat(count.get()).isZero();
        assertThat(
                        MultilingualQueries.parse(
                                text, MODEL, east, Turn.NEW, fixture.queries, Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(count.get()).isPositive();
        var result =
                MultilingualQueries.parse(
                        text, MODEL, USER, Turn.NEW, fixture.queries, Mode.ACTIVE);
        assertThat(result).isInstanceOf(ParseOutcome.Understood.class);
        assertThat(((ParseOutcome.Understood) result).query().filters())
                .isEqualTo(FilterNode.leaf("area", "eq", "华南"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Break it down by channel",
                "split by channel",
                "split it by channel instead",
                "change the grouping to channel",
                "switch grouping to channel",
                "switch to channel"
            })
    void changesGroupingWithoutDroppingThePreviousPeriodAndExclusion(String text) {
        var first = read("GMV last month by area excluding east");
        var next = read(text, MODEL, new Turn(first.frame(), null));
        assertThat(next.followUp()).isNotNull();
        assertThat(next.query().time()).isEqualTo(first.query().time());
        assertThat(next.query().filters()).isEqualTo(first.query().filters());
        assertThat(next.query().dimensions()).extracting("dimension").containsExactly("channel");
        assertThat(MultilingualQueries.parse(text, MODEL, USER, Turn.NEW, F.queries, Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void handlesPossessivePeriodsAndActualUnlistedMembers() {
        var d = MODEL.dimension("area").orElseThrow();
        var model =
                MODEL.toBuilder()
                        .putDimension(
                                new Dimension(
                                        d.key(),
                                        d.name(),
                                        d.synonyms(),
                                        d.domain(),
                                        d.type(),
                                        d.parent(),
                                        List.of()))
                        .build();
        var q =
                read("How much were last month's refund amount by channel?", model, Turn.NEW)
                        .query();
        assertThat(q.time().range().relative()).isEqualTo("last_month");
        var same = read("Last month’s refund amount by channel，排除 华东", model, Turn.NEW).query();
        assertThat(same.filters()).isEqualTo(FilterNode.leaf("area", "ne", "华东"));
        assertThat(read("上月 GMV by 渠道，不含华东", model, Turn.NEW).query().filters())
                .isEqualTo(same.filters());
        var east = DemoModel.analyst("east", "华东");
        assertThat(
                        MultilingualQueries.parse(
                                "上月 GMV by 渠道，不含华南", model, east, Turn.NEW, F.queries, Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(
                        MultilingualQueries.parse(
                                "Break it down by channel and add an unknown filter",
                                model,
                                USER,
                                new Turn(
                                        io.staffos.agent.nlq.QuestionFrame.fromQuery(
                                                same, List.of()),
                                        null),
                                F.queries,
                                Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void usesLocalDirectSumEvidenceButNeverExportsOrInventsAliases() {
        var b = MODEL.toBuilder();
        BusinessMeasuresTest.add(b, "total_flow", "访问合计", "次", "visit_user_cnt", AggFunction.SUM);
        var model = b.build();
        var english = "Show visit user cnt by channel last week";
        assertThat(read(english, model, Turn.NEW).query().metrics())
                .extracting("metric")
                .containsExactly("total_flow");
        assertThat(read("Show 访问用户数 by channel last week", model, Turn.NEW).query().metrics())
                .extracting("metric")
                .containsExactly("total_flow");
        assertThat(MultilingualQueries.recall(english, model, USER)).isEmpty();
        var analyst = DemoModel.analyst("east", "华东");
        assertThat(
                        MultilingualQueries.parse(
                                english, model, analyst, Turn.NEW, F.queries, Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(
                        MultilingualQueries.parse(
                                "Show pay amount last month",
                                model,
                                USER,
                                Turn.NEW,
                                F.queries,
                                Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
        BusinessMeasuresTest.add(b, "other_flow", "另一个合计", "次", "visit_user_cnt", AggFunction.SUM);
        assertThat(
                        MultilingualQueries.parse(
                                english, b.build(), USER, Turn.NEW, F.queries, Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void refusesNewSensitiveOrContradictoryPhysicalEvidence() {
        var b = MODEL.toBuilder();
        BusinessMeasuresTest.add(b, "raw_flow", "访问合计", "次", "visit_user_cnt", AggFunction.SUM);
        var table = MODEL.table("warehouse", "fct_trade_di").orElseThrow();
        var columns =
                table.columns().stream()
                        .map(c ->
                                "visit_user_cnt".equals(c.name())
                                        ? new PhysicalTable.Column(
                                                c.name(), c.type(), 2, c.description())
                                        : c)
                        .toList();
        var restricted =
                b.putTable(
                                new PhysicalTable(
                                        table.dataSource(),
                                        table.name(),
                                        table.description(),
                                        columns,
                                        table.rowPolicies()))
                        .build();
        var admin = DemoModel.admin("ada");
        for (var text : List.of("Show visit user cnt last month", "Show 访问用户数 last month")) {
            assertThat(
                            MultilingualQueries.parse(
                                    text, restricted, admin, Turn.NEW, F.queries, Mode.ACTIVE))
                    .as(text)
                    .isInstanceOf(ParseOutcome.Clarify.class);
        }
        var conflict = MODEL.toBuilder();
        BusinessMeasuresTest.add(conflict, "numeric", "核实量", "公斤", "pay_amount", AggFunction.SUM);
        var delayed = conflict.build();
        assertThat(
                        MultilingualQueries.parse(
                                "Show pay amount last month",
                                delayed,
                                admin,
                                Turn.NEW,
                                F.queries,
                                Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void anAliasOnOneAxisCannotHideAnUnlistedRealValueOnAnother() {
        var d = MODEL.dimension("area").orElseThrow();
        var plain =
                new Dimension(
                        d.key(),
                        d.name(),
                        d.synonyms(),
                        d.domain(),
                        d.type(),
                        d.parent(),
                        List.of());
        var model =
                MODEL.toBuilder()
                        .putDimension(plain)
                        .putDimension(
                                MODEL.dimension("channel").orElseThrow().withValueAlias("直播", "华东"))
                        .build();
        assertThat(
                        MultilingualQueries.parse(
                                "GMV last week excluding 华东",
                                model,
                                USER,
                                Turn.NEW,
                                F.queries,
                                Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(read("GMV last week where area = 华东", model, Turn.NEW).query().filters())
                .isEqualTo(FilterNode.leaf("area", "eq", "华东"));
        assertThat(read("GMV last week where channel = 华东", model, Turn.NEW).query().filters())
                .isEqualTo(FilterNode.leaf("channel", "eq", "直播"));
    }

    @Test
    void quotesProtectAValueButNeverSupplyAMetricOrACommand() {
        var d = MODEL.dimension("area").orElseThrow().withValueAlias("华东", "Yesterday and GMV");
        var model = MODEL.toBuilder().putDimension(d).build();
        var query =
                read("GMV last month where area = “Yesterday and GMV”", model, Turn.NEW).query();
        assertThat(query.filters()).isEqualTo(FilterNode.leaf("area", "eq", "华东"));
        assertThat(query.time().range().relative()).isEqualTo("last_month");
        for (var question :
                List.of(
                        "show “GMV” last month",
                        "GMV last month where area = \"east",
                        "GMV last month where area = \uE000",
                        "GMV last month where area = “east” plus",
                        "GMV last month where area = “east” “south”")) {
            assertThat(
                            MultilingualQueries.parse(
                                    question, model, USER, Turn.NEW, F.queries, Mode.ACTIVE))
                    .as(question)
                    .isInstanceOf(ParseOutcome.Clarify.class);
        }
        assertThat(
                        MultilingualQueries.parse(
                                "what about GMV last week",
                                model,
                                USER,
                                new Turn(null, null, true),
                                F.queries,
                                Mode.ACTIVE))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void aGroupingEditRetainsTheExecutedBaselineAcrossMidnight() {
        var initial = read("GMV by area this month MoM");
        var day = AgentFixture.ANCHOR;
        // 跨日时会话将上轮的相对时间固定为当时真正执行的范围。
        var executed = TimeRange.absolute(day.withDayOfMonth(1), day.minusDays(1));
        var previous = initial.frame().withPeriod(executed);
        var changed = read("split by channel", MODEL, new Turn(previous, null));
        assertThat(changed.followUp()).isNotNull();
        assertThat(changed.query().dimensions()).extracting("dimension").containsExactly("channel");
        assertThat(changed.query().time().range()).isEqualTo(executed);
        assertThat(changed.query().time().compare()).containsExactly("mom");
        assertThat(changed.query().time()).isEqualTo(previous.toQuery().time());
        var baseline =
                F.queries
                        .execute(changed.query(), USER)
                        .lineage()
                        .resolvedTime()
                        .compare()
                        .get("mom");
        assertThat(baseline.start()).isEqualTo(day.withDayOfMonth(1).minusMonths(1));
        assertThat(baseline.end()).isEqualTo(day.minusDays(1).minusMonths(1));
        var moved = read("what about last week?", MODEL, new Turn(changed.frame(), null));
        assertThat(moved.query().time().range().relative()).isEqualTo("last_week");
        assertThat(moved.query().time().compare()).containsExactly("wow");
        var override = read("split by channel YoY", MODEL, new Turn(previous, null));
        assertThat(override.query().time().range()).isEqualTo(executed);
        assertThat(override.query().time().compare()).containsExactly("yoy");
    }
}
