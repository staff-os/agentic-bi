package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.SpokenQuery;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BusinessMeasuresTest {
    private static final Scope USER = DemoModel.steward("qa");
    private static final AgentFixture F = new AgentFixture();
    private static final SemanticModel MODEL =
            F.semantics.update(b -> {
                add(b, "sample_n", "抽检记录数", "条", "dt", AggFunction.COUNT);
                add(b, "tested", "检验箱数", "箱", "visit_user_cnt", AggFunction.SUM);
                add(b, "passed", "合格箱数", "箱", "pay_user_cnt", AggFunction.SUM);
                add(b, "expense", "仓储费", "元", "refund_amount", AggFunction.SUM);
                return b;
            });

    private static void add(
            SemanticModel.Builder b,
            String key,
            String name,
            String unit,
            String field,
            AggFunction op) {
        String id = key + "@v1";
        b.putMetric(
                new Metric(
                        key,
                        name,
                        List.of(),
                        "",
                        "trade",
                        MetricType.ATOMIC,
                        unit,
                        "number",
                        io.staffos.semantic.model.Enums.Polarity.HIGHER_BETTER,
                        id,
                        "qa",
                        List.of(),
                        null));
        b.putCaliber(
                new MetricCaliber(
                        id,
                        key,
                        1,
                        "ds_trade",
                        new Aggregation(op, field),
                        null,
                        null,
                        List.of(),
                        "dt",
                        op == AggFunction.AVG ? Additivity.NON_ADDITIVE : Additivity.ADDITIVE,
                        "",
                        null,
                        null,
                        CaliberStatus.ACTIVE,
                        null,
                        null,
                        null));
    }

    private static ParseOutcome.Understood parse(String text) {
        return SpokenQuery.read(
                text, MODEL, MODEL.dataset("ds_trade").orElseThrow(), USER, F.queries);
    }

    @Test
    void linksOnlyBoundValuesAndAmounts() {
        var b = MODEL.toBuilder();
        add(b, "freight", "运输花费", "元", "refund_amount", AggFunction.SUM);
        var m = b.build();
        var parsed = F.rules.parse("这个月各渠道分别带来了多少检验箱数，花了多少运输费？", m, USER);
        assertThat(parsed).isInstanceOf(ParseOutcome.Understood.class);
        var result = ((ParseOutcome.Understood) parsed).frame();
        assertThat(result.metrics()).containsExactlyInAnyOrder("tested", "freight");
        assertThat(result.dimensions()).containsExactly("channel");
        assertThat(result.range()).isEqualTo("this_month");
        var filter = F.rules.parse("上周华东大区来自直播间的检验箱数和合格箱数分别是多少？", m, USER);
        assertThat(filter).isInstanceOf(ParseOutcome.Understood.class);
        assertThat(((ParseOutcome.Understood) filter).frame().filters())
                .containsEntry("area", List.of("华东"))
                .containsEntry("channel", List.of("直播"));
        for (String text :
                List.of(
                        "上周来自不存在渠道的检验箱数",
                        "上周不来自直播的检验箱数",
                        "上周来自直播团的检验箱数",
                        "上周各渠道不带来多少检验箱数",
                        "上周各渠道带来了多少新增检验箱数",
                        "上周各渠道检验箱数，花了多少未知费？")) {
            assertThat(F.rules.parse(text, m, USER))
                    .as(text)
                    .isInstanceOf(ParseOutcome.Clarify.class);
        }
        add(b, "other", "运输费用", "元", "refund_amount", AggFunction.SUM);
        var ambiguous = F.rules.parse("各渠道检验箱数，花了多少运输费？", b.build(), USER);
        assertThat(ambiguous).isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(((ParseOutcome.Clarify) ambiguous).options()).isEmpty();
    }

    @Test
    void modelCannotDropTheSourceOrTheSecondMeasure() {
        var b = MODEL.toBuilder();
        add(b, "promo", "推广费用", "元", "refund_amount", AggFunction.SUM);
        var m = b.build();
        var llm =
                new LlmQuestionParser(
                        (system, text) ->
                                """
                                {"version":"semq/v1","metrics":["tested"],"time":{"range":"last_week"}}
                                """,
                        F.queries,
                        F.rules);
        var filtered = (ParseOutcome.Understood) llm.parse("上周来自直播的检验箱数", m, USER);
        assertThat(filtered.source()).isEqualTo("rule");
        assertThat(filtered.frame().filters()).containsEntry("channel", List.of("直播"));
        var both = (ParseOutcome.Understood) llm.parse("上周检验箱数，花了多少推广费？", m, USER);
        assertThat(both.source()).isEqualTo("rule");
        assertThat(both.frame().metrics()).containsExactlyInAnyOrder("tested", "promo");
    }

    @Test
    void publishedAverageKeepsItsOrderingAfterChangingDates() {
        var builder = MODEL.toBuilder();
        add(builder, "average_passed", "平均合格箱数", "箱", "pay_user_cnt", AggFunction.AVG);
        var model = builder.build();
        var ds = model.dataset("ds_trade").orElseThrow();
        var first = SpokenQuery.read("上周按渠道平均合格箱数从高到低排", model, ds, USER, F.queries);
        assertThat(first).isNotNull();
        assertThat(first.query().metrics())
                .containsExactly(SemanticQuery.MetricRef.of("average_passed"));
        assertThat(first.query().orderBy())
                .containsExactly(new SemanticQuery.OrderBy("average_passed", true));
        var saved = io.staffos.agent.nlq.QuestionFrame.fromMap(first.frame().toMap());
        var next =
                (ParseOutcome.Understood)
                        F.rules.parse(
                                "那上月呢", model, USER, new io.staffos.agent.nlq.Turn(saved, null));
        assertThat(next.query().orderBy()).isEqualTo(first.query().orderBy());
        assertThat(next.query().dimensions()).isEqualTo(first.query().dimensions());
        assertThat(next.query().limit()).isNull();
        assertThat(next.query().time().range().relative()).isEqualTo("last_month");
    }

    @Test
    void aDateFollowUpKeepsTheOtherMeasureAlongsideAPublishedAverage() {
        var builder = MODEL.toBuilder();
        add(builder, "average_passed", "平均合格箱数", "箱", "pay_user_cnt", AggFunction.AVG);
        var model = builder.build();
        var ds = model.dataset("ds_trade").orElseThrow();
        for (var text : List.of("上周平均合格箱数和检验箱数合计", "上周检验箱数合计和平均合格箱数")) {
            var first = SpokenQuery.read(text, model, ds, USER, F.queries);
            assertThat(first).as(text).isNotNull();
            assertThat(first.query().metrics()).hasSize(2).allMatch(m -> m.projection() == null);
            var saved = io.staffos.agent.nlq.QuestionFrame.fromMap(first.frame().toMap());
            var next =
                    (ParseOutcome.Understood)
                            F.rules.parse(
                                    "那上月呢",
                                    model,
                                    USER,
                                    new io.staffos.agent.nlq.Turn(saved, null));
            assertThat(next.query().time().range().relative()).isEqualTo("last_month");
            assertThat(next.query().metrics()).isEqualTo(first.query().metrics());
            assertThat(next.frame().metrics())
                    .containsExactlyInAnyOrder("average_passed", "tested");
        }
    }

    @Test
    void dateEditsKeepTheCompleteComparisonOnBothTurns() {
        var session = F.agent.createSession(USER, "记录比较追问").id();
        var original = parse("上周合格箱数低于检验箱数的抽检记录有多少条").query();
        var source =
                F.events.append(
                        session,
                        io.staffos.agent.event.EventType.ANSWER,
                        Map.of("query", original, "result", F.queries.execute(original, USER)));
        for (String question : List.of("那上月呢", "本周呢")) {
            F.agent.ask(session, question, USER);
            var events = F.events.after(session, source.seq());
            source = events.get(events.size() - 2);
            assertThat(source.type()).isEqualTo(io.staffos.agent.event.EventType.ANSWER);
            var changed = (SemanticQuery) source.payload().get("query");
            assertThat(changed.filters()).isEqualTo(original.filters());
            assertThat(changed.metrics()).isEqualTo(original.metrics());
            assertThat(changed.time().range().relative())
                    .isEqualTo(question.contains("上月") ? "last_month" : "this_week");
            assertThat(source.payload()).doesNotContainKey("frame");
        }
    }

    @Test
    void comparesTwoAuthorizedFieldsBeforeCounting() {
        var parsed = parse("上周合格箱数低于检验箱数的抽检记录有多少条");
        assertThat(parsed).isNotNull();
        var q = parsed.query();
        assertThat(q.filters().op()).isEqualTo("lt_field");
        assertThat(q.filters().value()).isEqualTo("visit_user_cnt");
        var scope = DemoModel.analyst("restricted", "华东");
        var r = F.queries.execute(q, scope);
        // 使用引擎执行独立对照查询，保留原始行权限和逐行比较的数值核对。
        var executor = new JdbcQueryExecutor(Map.of("warehouse", F.warehouse));
        var reference =
                executor.execute(
                        "warehouse",
                        "SELECT COUNT(*) AS expected_count FROM fct_trade_di f JOIN dim_region r ON"
                                + " f.region_code=r.region_code WHERE r.area=? AND f.dt"
                                + " BETWEEN '2026-12-07' AND '2026-12-13' AND"
                                + " f.pay_user_cnt<f.visit_user_cnt",
                        List.of("华东"),
                        Duration.ofSeconds(5),
                        1);
        assertThat(reference.rows()).hasSize(1);
        assertThat(((Number) r.rows().getFirst().get("sample_n")).longValue())
                .isEqualTo(
                        ((Number) reference.rows().getFirst().get("expected_count")).longValue());
        assertThat(r.lineage().fields())
                .filteredOn(f -> f.role().equals("QUERY_FILTER"))
                .extracting(f -> f.fieldKey())
                .contains("pay_user_cnt", "visit_user_cnt");
        var reverse = parse("上周合格箱数比检验箱数多的抽检记录，共几条");
        assertThat(reverse.query().filters().op()).isEqualTo("gt_field");
        assertThat(F.queries.execute(reverse.query(), scope).lineage().queryFingerprint())
                .isNotEqualTo(r.lineage().queryFingerprint());
    }

    @Test
    void unitScaleAndAllocationUseTheWholePeriod() {
        var request = parse("上月每十箱检验箱中平均合格几箱");
        assertThat(request).isNotNull();
        var result = F.queries.execute(request.query(), USER);
        var row = result.rows().getFirst();
        double expected =
                ((Number) row.get("passed")).doubleValue()
                        * 10
                        / ((Number) row.get("tested")).doubleValue();
        assertThat(((Number) row.get("per_quantity")).doubleValue())
                .isCloseTo(expected, within(0.000001));
        assertThat(result.columns().getLast().unit()).isEqualTo("箱");
        var allocated = parse("将上月仓储费均摊给合格箱数，每箱多少钱");
        assertThat(allocated.query().derived().getFirst().expr())
                .isEqualTo("ratio(expense, passed)");
        var allocation = F.queries.execute(allocated.query(), USER);
        assertThat(allocation.rows()).isNotEmpty();
        assertThat(allocation.columns().getLast().unit()).isEqualTo("元/箱");
    }

    @Test
    void allocationUsesThePublishedMetricOnlyForTheExactFormula() {
        var cost =
                new Metric(
                        "cost_per_box",
                        "每箱仓储成本",
                        List.of(),
                        "",
                        "trade",
                        MetricType.COMPOSITE,
                        "元/箱",
                        "number",
                        io.staffos.semantic.model.Enums.Polarity.LOWER_BETTER,
                        "cost_per_box@v1",
                        "qa",
                        List.of("expense", "tested"),
                        null);
        var caliber =
                new MetricCaliber(
                        "cost_per_box@v1",
                        cost.key(),
                        1,
                        "",
                        null,
                        null,
                        null,
                        List.of(),
                        "",
                        Additivity.NON_ADDITIVE,
                        "",
                        null,
                        null,
                        CaliberStatus.ACTIVE,
                        "qa",
                        "(expense / tested)",
                        null);
        var model = MODEL.toBuilder().putMetric(cost).putCaliber(caliber).build();
        var ds = model.dataset("ds_trade").orElseThrow();
        for (var text :
                List.of(
                        "上月每箱检验箱数对应多少仓储费",
                        "上月将仓储费均摊给检验箱数，每箱多少钱",
                        "上月每箱的仓储费，用仓储费合计除以检验箱数合计",
                        "上月仓储费除以检验箱数")) {
            var parsed = SpokenQuery.read(text, model, ds, USER, F.queries);
            assertThat(parsed).as(text).isNotNull();
            assertThat(parsed.query().metrics())
                    .as(text)
                    .containsExactly(SemanticQuery.MetricRef.of(cost.key()));
            assertThat(parsed.query().derived()).isEmpty();
        }
        var other = SpokenQuery.read("上月检验箱数除以仓储费", model, ds, USER, F.queries);
        assertThat(other.query().derived().getFirst().expr()).isEqualTo("ratio(tested, expense)");
    }

    @ParameterizedTest
    @ValueSource(strings = {"一", "1"})
    void quantityPerOneKeepsItsNumericUnit(String scale) {
        var query = parse("上月每" + scale + "箱检验箱中平均合格几箱").query();
        var result = F.queries.execute(query, USER);
        var column = result.columns().getLast();
        assertThat(column.format()).isEqualTo("number");
        assertThat(column.unit()).isEqualTo("箱");
        var row = result.rows().getFirst();
        double expected =
                ((Number) row.get("passed")).doubleValue()
                        / ((Number) row.get("tested")).doubleValue();
        assertThat(((Number) row.get("per_quantity")).doubleValue())
                .isCloseTo(expected, within(0.000001));
    }

    @Test
    void recordModifierMustBindAnActualValue() {
        var named = parse("上月推荐抽检记录的仓储费有多少");
        assertThat(named).isNotNull();
        assertThat(named.query().filters().field()).isEqualTo("channel");
        assertThat(named.query().filters().value()).isEqualTo("推荐");
        assertThat(parse("上月延期抽检记录的仓储费有多少")).isNull();
        assertThat(parse("上月不是推荐抽检记录的仓储费有多少")).isNull();
    }

    @Test
    void equalityAndExplicitDivisionRespectTheOperandOrder() {
        var row = parse("同一抽检记录的检验箱数等于合格箱数的，上周里有多少条");
        assertThat(row).isNotNull();
        assertThat(row.query().filters().op()).isEqualTo("eq_field");
        var division = parse("上月每箱的仓储费，用仓储费合计除以检验箱数合计");
        assertThat(division).isNotNull();
        assertThat(division.query().derived().getFirst().expr())
                .isEqualTo("ratio(expense, tested)");
        assertThat(parse("上月每公斤的仓储费，用仓储费合计除以检验箱数合计")).isNull();
        assertThat(parse("上月每个大区自己的成交额中，推荐占多少").query().dimensions().getFirst().dimension())
                .isEqualTo("area");
    }

    @Test
    void rejectsUnitChangesWithoutACompatibleDimension() {
        var grams = io.staffos.query.protocol.QuantityUnit.parse("克");
        var kilograms = io.staffos.query.protocol.QuantityUnit.parse("公斤");
        assertThat(kilograms.from("weight", "克").expr()).isEqualTo("weight * 1.0 / 1000.0");
        assertThat(grams.from("weight", "千克").expr()).isEqualTo("weight * 1000.0 / 1.0");
        assertThat(grams.from("weight", "元")).isNull();
        assertThat(io.staffos.query.protocol.QuantityUnit.parse("包")).isNull();
        assertThat(parse("上月仓储费换算成公斤")).isNull();
    }

    @Test
    void withinOneRegionOnlyTheNumeratorHasTheChannel() {
        var hit = parse("上月华东的成交额中，直播占多少");
        assertThat(hit.query().filters().value()).isEqualTo("华东");
        assertThat(hit.query().metrics().getFirst().projection().value()).isEqualTo("直播");
        assertThat(hit.query().metrics().getLast().projection()).isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上周合格箱数比仓储费少的抽检记录，共几条",
                "上周每十箱检验箱中平均合格几米",
                "上月每百箱检验箱中未知动作几箱",
                "上月华东的成交额中，华南占多少",
                "上周检验箱数低于合格箱数的抽检记录有几人"
            })
    void unknownOrConflictingOperandsNeverLoseRequirements(String text) {
        assertThat(parse(text)).isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "refund_amount",
                "top_buyer_phone",
                "visit_user_cnt + 1",
                "channel",
                "pay_user_cnt",
                "absent"
            })
    void rightHandSideCannotBypassTheCatalog(String ref) {
        String json =
                """
                {"version":"semq/v1","dataset":"ds_trade","metrics":["sample_n"],"time":{"range":"last_month"},"filters":{"field":"pay_user_cnt","op":"lt_field","value":"%s"}}
                """
                        .formatted(ref);
        SemanticQuery query = F.queries.parser().parse(json);
        assertThatThrownBy(() -> F.queries.compile(query, MODEL, USER))
                .isInstanceOf(BiException.class);
    }
}
