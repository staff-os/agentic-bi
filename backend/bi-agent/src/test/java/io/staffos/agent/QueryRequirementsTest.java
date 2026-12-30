package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QueryRequirements;
import io.staffos.agent.nlq.Turn;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import org.junit.jupiter.api.Test;

class QueryRequirementsTest {
    @Test
    void requireAnExplicitScopeOnlyWhenTheNewGroupClauseIsUnfinished() {
        var grouped =
                plan(
                        ",\"dimensions\":[\"channel\"],\"having\":{\"field\":\"gmv\",\"op\":\"gt\",\"value\":45}");
        assertThat(QueryRequirements.problem("按渠道看成交额超过45的", grouped, MODEL)).contains("汇总");
        assertThat(QueryRequirements.problem("按渠道看成交额合计超过45的", grouped, MODEL)).isNull();
        assertThat(QueryRequirements.problem("只保留超过45的", grouped, MODEL)).isNull();
    }

    @Test
    void aMeasurementBasisCannotBeDroppedFromTheOutput() {
        var total = plan(",\"dimensions\":[\"channel\"]");
        for (var question :
                List.of("各渠道每千克的成交额", "每升营业额按渠道统计", "按渠道查每千米金额", "revenue per hour by channel")) {
            assertThat(QueryRequirements.problem(question, total, MODEL))
                    .as(question)
                    .contains("分母");
        }
        assertThat(QueryRequirements.problem("各渠道的成交额", total, MODEL)).isNull();
        var original = MODEL.metric("gmv").orElseThrow();
        var price =
                new io.staffos.semantic.model.Metric(
                        original.key(),
                        original.name(),
                        original.synonyms(),
                        original.description(),
                        original.domain(),
                        original.type(),
                        "元/kg",
                        original.format(),
                        original.polarity(),
                        original.defaultCaliber(),
                        original.owner(),
                        List.of(),
                        null);
        var priced = MODEL.toBuilder().putMetric(price).build();
        assertThat(QueryRequirements.problem("各渠道每公斤的成交额", total, priced)).isNull();
        assertThat(QueryRequirements.problem("各渠道每克的成交额", total, priced)).contains("分母");
    }

    @Test
    void negativeDirectionAbsoluteYearAndImplicitMonthCannotBeReinterpreted() {
        var wrong = plan(",\"time\":{\"range\":{\"start\":\"2025-04-29\",\"end\":\"2025-04-30\"}}");
        var now = java.time.LocalDate.of(2026, 5, 7);
        assertThat(QueryRequirements.problem("上月最后两天的成交额", wrong, MODEL, now)).isNotNull();
        assertThat(QueryRequirements.problem("2026年4月最后2天的成交额", wrong, MODEL, now)).isNotNull();
        var desc =
                plan(
                        ",\"dimensions\":[\"area\"],\"order_by\":[{\"field\":\"gmv\",\"desc\":true}],\"limit\":1");
        assertThat(QueryRequirements.problem("哪个大区成交额最低", desc, MODEL)).isNotNull();
        assertThat(QueryRequirements.problem("哪个大区成交额最高", desc, MODEL)).isNull();
    }

    @Test
    void protectsTheActualPairMembershipAcrossBothOrderings() {
        var paired =
                plan(
                        """
                        ,"filters":{"or":[
                        {"and":[{"field":"area","op":"eq","value":"华东"},{"field":"channel","op":"eq","value":"直播"}]},
                        {"and":[{"field":"area","op":"eq","value":"华南"},{"field":"channel","op":"eq","value":"搜索"}]}]}
                        """);
        assertThat(QueryRequirements.problem("华东的直播和华南的搜索，成交额合计", paired, MODEL)).isNull();
        assertThat(QueryRequirements.problem("华东的搜索和华南的直播，成交额合计", paired, MODEL)).isNotNull();
        assertThat(QueryRequirements.problem("华南的搜索和华东的直播，成交额合计", paired, MODEL)).isNull();
    }

    @Test
    void repeatedGroupNamesAndOrderCannotEraseOneOfTheRequestedDimensions() {
        var flat = plan("");
        var one = plan(",\"dimensions\":[\"area\"]");
        for (String question : List.of("分别按大区和渠道列出各组成交额", "每个大区按渠道细分，汇总成交额")) {
            assertThat(QueryRequirements.problem(question, flat, MODEL)).isNotNull();
            assertThat(QueryRequirements.problem(question, one, MODEL)).isNotNull();
        }
        assertThat(QueryRequirements.problem("各大区的成交额从低到高，显示全部", one, MODEL)).isNotNull();
    }

    private static final AgentFixture F = new AgentFixture();
    private static final SemanticModel MODEL = DemoModel.load(AgentFixture.ANCHOR);

    private static SemanticQuery plan(String tail) {
        return F.queries
                .parser()
                .parse("{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"]" + tail + "}");
    }

    @Test
    void rejectsPartialGroupOrCartesianProductAndMissingMembership() {
        var partial = plan(",\"dimensions\":[\"area\"]");
        assertThat(QueryRequirements.problem("按大区和渠道统计成交额", partial, MODEL)).isNotNull();
        assertThat(QueryRequirements.problem("每个大区按渠道细分，汇总成交额", partial, MODEL)).isNotNull();
        assertThat(
                        QueryRequirements.problem(
                                "按大区和渠道统计成交额",
                                plan(",\"dimensions\":[\"area\",\"channel\"]"),
                                MODEL))
                .isNull();
        var cross =
                plan(
                        """
                        ,"filters":{"and":[{"field":"area","op":"in","value":["华东","华北"]},{"field":"channel","op":"in","value":["直播","搜索"]}]}
                        """);
        assertThat(QueryRequirements.problem("华北的直播和华东的搜索，成交额总和", cross, MODEL)).isNotNull();
        assertThat(QueryRequirements.problem("华东和华北，直播和搜索四种组合的成交额", cross, MODEL)).isNull();
        assertThat(
                        QueryRequirements.problem(
                                "上周特华东成交额",
                                plan(
                                        ",\"filters\":{\"field\":\"area\",\"op\":\"eq\",\"value\":\"华东\"}"),
                                MODEL))
                .isNotNull();
    }

    @Test
    void explicitTimeAndScopeAreIndependentFromRanking() {
        var latest =
                plan(
                        ",\"time\":{\"range\":{\"start\":\"2026-04-01\",\"end\":\"2026-04-30\"}},\"limit\":2");
        assertThat(QueryRequirements.problem("四月最后两天的成交额", latest, MODEL)).isNotNull();
        var slice = plan(",\"time\":{\"range\":{\"start\":\"2026-04-29\",\"end\":\"2026-04-30\"}}");
        assertThat(QueryRequirements.problem("四月最后两天的成交额", slice, MODEL)).isNull();
        var list =
                plan(
                        ",\"dimensions\":[\"area\"],\"order_by\":[{\"field\":\"gmv\",\"desc\":true}],\"limit\":10");
        assertThat(QueryRequirements.problem("哪个大区成交额最高", list, MODEL)).isNotNull();
        assertThat(QueryRequirements.problem("列出成交额最高的10个大区", list, MODEL)).isNull();
        var all =
                plan(",\"dimensions\":[\"area\"],\"order_by\":[{\"field\":\"gmv\",\"desc\":true}]");
        assertThat(QueryRequirements.problem("各大区按成交额从多到少排列，别只列第一名", all, MODEL)).isNull();
        assertThat(QueryRequirements.problem("各大区从多到少，不要仅保留前十名", list, MODEL)).isNotNull();
        var share =
                plan(
                        ",\"dimensions\":[\"area\"],\"derived\":[{\"name\":\"x\",\"expr\":\"share(gmv)\"}]");
        assertThat(QueryRequirements.problem("按大区汇总直播成交额占该大区总额的比例", share, MODEL)).isNotNull();
    }

    @Test
    void unknownModifiersAndInterleavedMembersRejectPartialPlans() {
        var single = plan(",\"filters\":{\"field\":\"channel\",\"op\":\"eq\",\"value\":\"直播\"}");
        for (String prefix : List.of("彩", "滨", "山间", "临港", "新", "中")) {
            assertThat(QueryRequirements.problem("二月" + prefix + "直播的成交额", single, MODEL))
                    .as(prefix)
                    .isNotNull();
        }
        assertThat(QueryRequirements.problem("二月只看直播的成交额", single, MODEL)).isNull();
        assertThat(QueryRequirements.problem("上月沿海直播GMV", single, MODEL)).isNotNull();
        assertThat(QueryRequirements.problem("上月直播GMV", single, MODEL)).isNull();
        assertThat(QueryRequirements.problem("昨天侧直播成交额", single, MODEL)).isNotNull();
        assertThat(QueryRequirements.problem("3月份直播的成交额", single, MODEL)).isNull();
        assertThat(QueryRequirements.problem("列出昨日直播的成交额", single, MODEL)).isNull();
        assertThat(QueryRequirements.problem("上月渠道里直播的成交额", single, MODEL)).isNull();
        assertThat(QueryRequirements.problem("列出上月滨江直播的成交额", single, MODEL)).isNotNull();
        var alternatives =
                plan(
                        ",\"filters\":{\"or\":[{\"field\":\"area\",\"op\":\"eq\",\"value\":\"华南\"},{\"field\":\"channel\",\"op\":\"eq\",\"value\":\"直播\"}]}");
        assertThat(QueryRequirements.problem("上周华南或者直播的成交额", alternatives, MODEL)).isNull();
        var crossed =
                plan(
                        ",\"filters\":{\"and\":[{\"field\":\"channel\",\"op\":\"in\",\"value\":[\"直播\",\"搜索\"]},{\"field\":\"area\",\"op\":\"in\",\"value\":[\"华南\",\"华东\"]}]}");
        assertThat(QueryRequirements.problem("去年华南直播与华东搜索，成交额总和", crossed, MODEL)).isNotNull();
        assertThat(QueryRequirements.problem("去年华南和华东，渠道只看直播与搜索", crossed, MODEL)).isNull();
    }

    @Test
    void aCalendarPrefixInsideTheDimensionIsNotATimeGrain() {
        var d = MODEL.dimension("channel").orElseThrow();
        for (String column : List.of("月台编号", "日照等级", "天线型号", "周转库区", "年度项目")) {
            var model =
                    MODEL.toBuilder()
                            .putDimension(
                                    new io.staffos.semantic.model.Dimension(
                                            d.key(),
                                            column,
                                            List.of(),
                                            d.domain(),
                                            d.type(),
                                            d.parent(),
                                            d.values()))
                            .build();
            var q =
                    (ParseOutcome.Understood)
                            F.rules.parse(
                                    "上月GMV按" + column + "列出",
                                    model,
                                    DemoModel.steward("u"),
                                    Turn.NEW);
            assertThat(q.query().time().grain()).as(column).isNull();
            assertThat(q.query().dimensions()).extracting("dimension").containsExactly("channel");
            var daily =
                    (ParseOutcome.Understood)
                            F.rules.parse(
                                    "上月每天按" + column + "统计GMV",
                                    model,
                                    DemoModel.steward("u"),
                                    Turn.NEW);
            assertThat(daily.query().time().grain()).as(column).isEqualTo("day");
        }
    }

    @Test
    void aShorterQuestionCannotKeepAnOperatorAndLoseAnOperand() {
        for (var pair :
                List.of(
                        List.of("六月去掉南线的延误批次后发车数", "六月去掉南线的发车数"),
                        List.of("上月在近郊且车种为货车的运费", "上月在近郊且的运费"),
                        List.of("昨天返工后报废的零件数", "昨天的零件数"),
                        List.of("去年两项一共多少欧元", "去年两项一共多少"),
                        List.of("先按客群分组再按区域分组", "按客群分组"),
                        List.of("上月缺陷数没有填的报告数", "上月的报告数"),
                        List.of("过去七天将加工成本换成英镑", "过去七天将加工成本换成"),
                        List.of("上月按客户来源汇总运费", "上月按来源汇总运费"),
                        List.of("昨天下午在大区内的配送费", "昨天下午的配送费"))) {
            assertThat(QueryRequirements.wouldDrop(pair.getFirst(), pair.getLast())).isTrue();
        }
        assertThat(QueryRequirements.wouldDrop("请问，去年排除甲的订单数？", "去年排除甲的订单数")).isFalse();
    }

    @Test
    void checksBothColumnsAndDoesNotOfferLossyReplacement() {
        var multi =
                (ParseOutcome.Understood)
                        F.rules.parse("上周的成交额和退款额", MODEL, DemoModel.steward("u"), Turn.NEW);
        assertThat(OutputRequirements.check("成交额和退款额一共有多少公斤", multi, MODEL))
                .isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(OutputRequirements.check("成交额和退款额一共有多少人民币", multi, MODEL))
                .isInstanceOf(ParseOutcome.Understood.class);
        var text = "上月只看出货量为零的运输记录有几条";
        var unsafe =
                new ParseOutcome.Clarify(
                        "没有识别条件",
                        "replace",
                        text,
                        List.of(new ParseOutcome.Clarify.Option("重试", "上月运输记录有几条")));
        var clarified = (ParseOutcome.Clarify) OutputRequirements.check(text, unsafe, MODEL);
        assertThat(clarified.options()).isEmpty();
        assertThat(clarified.kind()).isEqualTo("revise");
        assertThat(clarified.actions(text))
                .containsExactly(new ParseOutcome.Clarify.Option("编辑原问题", text));
        assertThat(clarified.questions(text)).isEmpty();
        assertThat(QueryRequirements.problem(text, multi.query(), MODEL)).isNotNull();
    }
}
