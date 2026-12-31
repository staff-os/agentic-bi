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

    static void add(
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
    void splitActionAndQuotedNameMustMatchTheVisibleCatalog() {
        var builder = MODEL.toBuilder();
        add(builder, "shipping", "预付运费", "元", "pay_amount", AggFunction.SUM);
        add(builder, "return_cost", "退回费用", "元", "refund_amount", AggFunction.SUM);
        add(builder, "worktime", "平均处理秒数", "秒", "visit_user_cnt", AggFunction.AVG);
        var model = builder.build();
        java.util.function.Function<String, ParseOutcome.Understood> request =
                q ->
                        SpokenQuery.read(
                                q, model, model.dataset("ds_trade").orElseThrow(), USER, F.queries);
        assertThat(request.apply("交易渠道日汇总上周的运费一共预付了多少钱").frame().metrics())
                .containsExactly("shipping");
        assertThat(request.apply("交易渠道日汇总上周的运费一共收到了多少钱")).isNull();
        assertThat(request.apply("上周给《直播》检验了几箱").query().filters().value()).isEqualTo("直播");
        assertThat(request.apply("上周给《未知来源》检验了几箱")).isNull();
        assertThat(request.apply("上周给《直播》检验了几箱次品")).isNull();
        assertThat(request.apply("上周退完钱后净额多少？净额按退回费用扣减预付运费。")).isNull();
        var net = request.apply("上周退完钱后净额多少？净额按预付运费扣减退回费用。");
        assertThat(net.query().derived().getFirst().expr()).isEqualTo("shipping - return_cost");
        assertThat(request.apply("上周退完钱后净额多少？差额按预付运费扣减退回费用。")).isNull();
        var rank = request.apply("根据上月的平均处理秒数，取时长最短的三个渠道，同时展示平均秒数");
        assertThat(rank.query().limit()).isEqualTo(3);
        assertThat(rank.query().orderBy().getFirst().desc()).isFalse();
        assertThat(request.apply("根据上月的平均处理秒数，取时长最短的三个渠道，同时展示平均分钟数")).isNull();
    }

    @Test
    void restatedOperandsRequireTwoDifferentUnambiguousTotals() {
        var diff = parse("上月比较总检验箱数和总合格箱数，前者减后者");
        assertThat(diff).isNotNull();
        assertThat(diff.query().derived().getFirst().expr()).isEqualTo("tested - passed");
        assertThat(parse("上周比较总检验箱数与总合格箱数，后者减去前者").query().derived().getFirst().expr())
                .isEqualTo("passed - tested");
        assertThat(parse("上月比较总检验箱数和总合格箱数，前者减前者")).isNull();
        assertThat(parse("上月比较总检验箱数和总仓储费，后者减前者")).isNull();
        assertThat(parse("上月比较总检验箱数和总合格箱数，后者减前者，排除异常")).isNull();
        assertThat(parse("上月差了多少元？比较总检验箱数和总合格箱数，前者减后者")).isNull();
    }

    @Test
    void twoPairsNeverBecomeFourIndependentChoices() {
        var text = "上周华东的直播和华南的搜索，合计检验箱数";
        var parsed = parse(text);
        assertThat(parsed).isNotNull();
        var tree = parsed.query().filters();
        assertThat(tree.or()).hasSize(2);
        assertThat(tree.or().getFirst().and())
                .extracting(n -> n.value())
                .containsExactly("华东", "直播");
        assertThat(tree.or().getLast().and())
                .extracting(n -> n.value())
                .containsExactly("华南", "搜索");
        assertThat(parse("上周华东的直播和华南的未知值，合计检验箱数")).isNull();
        assertThat(parse("上周华东的直播和华南的上海，合计检验箱数")).isNull();
        assertThat(OutputRequirements.check(text, parse("上周华东的检验箱数"), MODEL))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(OutputRequirements.check(text, parsed, MODEL))
                .isInstanceOf(ParseOutcome.Understood.class);
        var limited = DemoModel.analyst("south", "华南");
        assertThat(
                        SpokenQuery.read(
                                text,
                                MODEL,
                                MODEL.dataset("ds_trade").orElseThrow(),
                                limited,
                                F.queries))
                .isNull();
        var scoped = parse("十月直播抽检记录中，每个大区各自合格箱数占该大区该渠道检验箱数的比例");
        assertThat(scoped).isNotNull();
        assertThat(scoped.query().filters().value()).isEqualTo("直播");
        assertThat(scoped.query().dimensions().getFirst().dimension()).isEqualTo("area");
        assertThat(scoped.query().derived().getFirst().expr()).isEqualTo("ratio(passed, tested)");
        assertThat(parse("十月直播抽检记录中，每个大区各自合格箱数占该大区该省份检验箱数的比例")).isNull();
    }

    @Test
    void sortingPhrasesVerifyTheRepeatedMetricAndBusinessTime() {
        var parsed = parse("本月第一天到昨天，仓储费按大区从高到低排，按金额来排");
        assertThat(parsed).isNotNull();
        assertThat(parsed.frame().dates().start().toString()).isEqualTo("2026-12-01");
        assertThat(parsed.frame().dates().end().toString()).isEqualTo("2026-12-14");
        assertThat(parsed.query().orderBy())
                .containsExactly(new SemanticQuery.OrderBy("expense", true));
        var saved = io.staffos.agent.nlq.QuestionFrame.fromMap(parsed.frame().toMap());
        var next =
                (ParseOutcome.Understood)
                        F.rules.parse(
                                "那上月呢", MODEL, USER, new io.staffos.agent.nlq.Turn(saved, null));
        assertThat(next.query().orderBy()).isEqualTo(parsed.query().orderBy());
        assertThat(next.query().limit()).isNull();
        assertThat(next.query().time().range().relative()).isEqualTo("last_month");
        assertThat(parse("本月第一天至昨天，检验箱数按大区升序排列，按金额来排")).isNull();
        var lowest = parse("上月哪个省的仓储费最低？列出省份和仓储费");
        assertThat(lowest.query().limit()).isEqualTo(1);
        assertThat(lowest.query().orderBy().getFirst().desc()).isFalse();
        assertThat(parse("上月哪个省的仓储费最低？列出省份和合格箱数")).isNull();
        assertThat(parse("从8月25日到9月3日这段时间检验箱数合计").frame().dates().end().toString())
                .isEqualTo("2026-09-03");
        assertThat(parse("从8月25日到9月3日共五天检验箱数合计")).isNull();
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

    private static SemanticModel withRatio(
            String key, String name, String unit, String numerator, String denominator) {
        var metric =
                new Metric(
                        key,
                        name,
                        List.of(),
                        "",
                        "trade",
                        MetricType.COMPOSITE,
                        unit,
                        "number",
                        io.staffos.semantic.model.Enums.Polarity.LOWER_BETTER,
                        key + "@v1",
                        "qa",
                        List.of(numerator, denominator),
                        null);
        var caliber =
                new MetricCaliber(
                        metric.defaultCaliber(),
                        metric.key(),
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
                        "(" + numerator + " / " + denominator + ")",
                        null,
                        null,
                        null);
        return MODEL.toBuilder().putMetric(metric).putCaliber(caliber).build();
    }

    @Test
    void scopedRatioKeepsTheSharedFilterAndGroupWhenUsingAPublishedMetric() {
        var model = withRatio("pass_rate", "合格率", "%", "passed", "tested");
        var ds = model.dataset("ds_trade").orElseThrow();
        var text = "十月直播抽检记录中，每个大区各自合格箱数占该大区该渠道检验箱数的比例";
        var parsed = SpokenQuery.read(text, model, ds, USER, F.queries);
        assertThat(parsed).isNotNull();
        var q = parsed.query();
        assertThat(q.metrics()).containsExactly(SemanticQuery.MetricRef.of("pass_rate"));
        assertThat(q.derived()).isEmpty();
        assertThat(q.filters()).isEqualTo(parse(text).query().filters());
        assertThat(q.dimensions()).isEqualTo(parse(text).query().dimensions());
    }

    @Test
    void allocationUsesThePublishedMetricOnlyForTheExactFormula() {
        var model = withRatio("cost_per_box", "每箱仓储成本", "元/箱", "expense", "tested");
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
                    .containsExactly(SemanticQuery.MetricRef.of("cost_per_box"));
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
    void eachGroupUsesItsOwnDenominatorEvenWhenPlainShareWouldCompile() {
        String question = "上月每个大区各自的检验箱数中，直播占几成";
        var initial = F.rules.parse(question, MODEL, USER, io.staffos.agent.nlq.Turn.NEW);
        assertThat(initial).isInstanceOf(ParseOutcome.Clarify.class);
        var picked =
                new DatasetPicker(F.queries)
                        .pinned(
                                question,
                                initial,
                                MODEL,
                                USER,
                                io.staffos.agent.nlq.Turn.NEW,
                                List.of("ds_trade"));
        assertThat(picked).isInstanceOf(ParseOutcome.Understood.class);
        var result = ((ParseOutcome.Understood) picked).query();
        assertThat(result.filters()).isNull();
        assertThat(result.metrics().getFirst().projection().value()).isEqualTo("直播");
        assertThat(result.metrics().getLast().projection()).isNull();
        assertThat(parse("上月每个大区各自的检验箱数中，未知渠道占几成")).isNull();
        assertThat(parse("上月平均每条合格多少箱").query().derived().getFirst().expr())
                .isEqualTo("ratio(passed, sample_n)");
        assertThat(parse("上月平均每条合格多少元")).isNull();
        assertThat(parse("上月的合格箱数和检验箱数，两列都要").frame().metrics())
                .containsExactly("passed", "tested");
        assertThat(parse("上月的合格箱数和检验箱数，三列都要")).isNull();
    }

    @Test
    void combinesOnlyConfirmedRecordSets() {
        var union = parse("上月华南或直播的抽检记录有几条");
        assertThat(union).isNotNull();
        assertThat(union.query().filters().or()).hasSize(2);
        var except = parse("上周统计华东以外大区的直播抽检记录有几条");
        assertThat(except).isNotNull();
        assertThat(except.query().filters().and())
                .extracting(n -> n.op())
                .containsExactly("ne", "eq");
        assertThat(parse("上周统计华东以外渠道的直播抽检记录有几条")).isNull();
        assertThat(parse("上周华东或未知的抽检记录有几条")).isNull();
        var mean = parse("上月平均每条仓储费，金额为零的也计一条");
        assertThat(mean.query().derived().getFirst().expr()).isEqualTo("ratio(expense, sample_n)");
        assertThat(parse("上月平均每条仓储费，金额为零的也计一箱")).isNull();
        assertThat(parse("上月平均每条检验箱数，金额为零的也计一条")).isNull();
        assertThat(parse("上周华东的抽检记录占当月全部抽检记录的比例")).isNull();
    }

    @Test
    void missingAndPresentUseOppositeNullPredicates() {
        var empty = parse("上月访问用户数为空的记录有几条");
        var filled = parse("上月访问用户数非空的抽检记录有多少条，零也算");
        assertThat(empty).isNotNull();
        assertThat(filled).isNotNull();
        assertThat(empty.query().filters().op()).isEqualTo("is_null");
        assertThat(empty.query().filters().value()).isEqualTo(true);
        assertThat(filled.query().filters().value()).isEqualTo(false);
        assertThat(parse("上月访问用户数为空的抽检记录有几条，零也算")).isNull();
        assertThat(parse("上月访问用户数为空的抽检记录有几人")).isNull();
        assertThat(parse("上月未知字段为空的记录有几条")).isNull();
        assertThat(parse("上月客户手机号为空的记录有几条")).isNull();
    }

    @Test
    void countThresholdAndShareKeepTheRequestedRecordScope() {
        var q = parse("上周单条检验箱数达到两百箱的共几条");
        assertThat(q).isNotNull();
        assertThat(q.query().filters().op()).isEqualTo("gte");
        assertThat(q.query().filters().value().toString()).isEqualTo("200");
        assertThat(parse("上周单条检验箱数达到两百元的共几条")).isNull();
        var share = parse("只看上月的华东抽检记录，直播抽检记录占该大区所有抽检记录的比例");
        assertThat(share).isNotNull();
        assertThat(share.query().filters().value()).isEqualTo("华东");
        assertThat(share.query().metrics().getFirst().projection().value()).isEqualTo("直播");
        assertThat(parse("只看上月的华东抽检记录，直播抽检记录占该渠道所有抽检记录的比例")).isNull();
        assertThat(parse("只看上月的华东抽检记录，华南抽检记录占该大区所有抽检记录的比例")).isNull();
    }

    @Test
    void differenceRatioBindsOnlyItsOwnAggregates() {
        var hit = parse("上月各大区的未通过率是多少？未通过率等于检验箱数减去合格箱数，再除以检验箱数。");
        assertThat(hit).isNotNull();
        assertThat(hit.query().dimensions()).hasSize(1);
        var result = F.queries.execute(hit.query(), USER);
        assertThat(result.columns().getLast().format()).isEqualTo("percent");
        var chart = new io.staffos.agent.chart.ChartAdvisor().advise(result);
        assertThat(chart.y()).containsExactly("calculated_value");
        assertThat(chart.percent()).isTrue();
        assertThat(new io.staffos.agent.chart.AnswerWriter().write(result)).contains("÷", "%");
        assertThat(result.rows())
                .isNotEmpty()
                .allSatisfy(row -> {
                    double tested = ((Number) row.get("tested")).doubleValue();
                    double passed = ((Number) row.get("passed")).doubleValue();
                    assertThat(((Number) row.get("calculated_value")).doubleValue())
                            .isCloseTo((tested - passed) / tested, within(0.000001));
                });
        assertThat(parse("上周检验箱数减去合格箱数，再除以仓储费")).isNull();
        assertThat(parse("上周仓储费减去合格箱数，再除以仓储费")).isNull();
        assertThat(parse("上周缺口率是多少？合格率等于检验箱数减去合格箱数，再除以检验箱数")).isNull();
        assertThat(parse("上周检验箱数减去合格箱数，再除以合格箱数").query().derived().getFirst().expr())
                .endsWith("/ passed");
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

    @Test
    void declaredArithmeticRejectsUnresolvedClausesAndConflictingDimensions() {
        assertThat(parse("上周总数量定义为检验箱数减去合格箱数，计算一下").query().derived().getFirst().expr())
                .isEqualTo("tested - passed");
        assertThat(parse("上周总金额定义为检验箱数减去合格箱数，计算一下")).isNull();
        assertThat(parse("上周仅看华东，忽略异常，检验箱数减去合格箱数")).isNull();
        assertThat(parse("上周检验箱数加上合格箱数，再除以检验箱数")).isNull();
        assertThat(parse("上周缺口率是多少？缺口率等于检验箱数减去合格箱数，再除以检验箱数加上合格箱数")).isNull();
    }
}
