package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.EntityLookup;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.SpokenQuery;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** 在不同业务词汇和度量单位下验证同一个解析过程。只使用本地演示仓库。 */
class SpokenCompositionTest {
    private static final AgentFixture F = new AgentFixture();
    private static final Scope USER = DemoModel.steward("reader");
    private static final SemanticModel BASE = F.semantics.current(USER);
    private static final Dataset SOURCE = BASE.dataset("ds_trade").orElseThrow();

    private ParseOutcome.Understood parse(String question) {
        return SpokenQuery.read(question, BASE, SOURCE, USER, F.queries);
    }

    @Test
    void pooledValuesAndGroupedThresholdsStaySeparate() {
        var pooled = parse("上月将华东与华南合为一组，两个合计多少元成交额");
        assertThat(pooled).isNotNull();
        assertThat(pooled.query().filters().value()).isEqualTo(List.of("华东", "华南"));
        assertThat(pooled.query().dimensions()).isEmpty();
        assertThat(parse("上月将华东与华南合为一组，三个合计多少元成交额")).isNull();
        assertThat(parse("上月将华东与直播合为一组，两个合计多少元成交额")).isNull();
        var restricted = DemoModel.analyst("onlySouth", "华南");
        assertThat(SpokenQuery.read("上月将华东与华南合为一组，两个合计多少元成交额", BASE, SOURCE, restricted, F.queries))
                .isNull();
        var having = parse("上月成交额合计超过1000元的渠道，列出渠道和成交额");
        assertThat(having).isNotNull();
        assertThat(having.query().filters()).isNull();
        assertThat(having.query().having()).isNotNull();
        assertThat(parse("上月成交额合计超过1000元的渠道，列出省份和成交额")).isNull();
        assertThat(parse("上月成交额合计超过1000吨的渠道，列出渠道和成交额")).isNull();
    }

    @Test
    void preserveColumnsAndOrder() {
        var q = parse("请把上月交易渠道日汇总的退款金额与成交额分别展示");
        assertThat(q).isNotNull();
        assertThat(q.frame().metrics()).containsExactly("refund_amount", "gmv");
        assertThat(q.query().detailRows()).isFalse();
        assertThat(q.frame().dimensions()).isEmpty();
        var result = F.queries.execute(q.query(), USER);
        var expected =
                new JdbcTemplate(F.warehouse)
                        .queryForMap(
                                "SELECT SUM(refund_amount) AS refunds,SUM(pay_amount) AS receipts"
                                        + " FROM fct_trade_di WHERE dt BETWEEN ? AND ? AND"
                                        + " is_test_account=0",
                                LocalDate.of(2026, 11, 1),
                                LocalDate.of(2026, 11, 30));
        var values = result.rows().getFirst();
        assertThat(new BigDecimal(values.get("refund_amount").toString()))
                .isEqualByComparingTo((BigDecimal) expected.get("refunds"));
        assertThat(new BigDecimal(values.get("gmv").toString()))
                .isEqualByComparingTo((BigDecimal) expected.get("receipts"));
        assertThat(parse("上月退款金额与未知费分别展示")).isNull();
        assertThat(parse("上周GMV和成交额分别统计")).isNull();
    }

    @Test
    void explicitlyRepeatedDayCountIsInclusive() {
        var q = parse("十月三十日至十一月二日共四天的退款金额总计多少元");
        assertThat(q).isNotNull();
        assertThat(q.frame().dates().start()).isEqualTo(LocalDate.of(2026, 10, 30));
        assertThat(q.frame().dates().end()).isEqualTo(LocalDate.of(2026, 11, 2));
        var two = parse("8月5日到6日这两天成交额合计多少钱");
        assertThat(two).isNotNull();
        assertThat(two.frame().dates().end()).isEqualTo(LocalDate.of(2026, 8, 6));
    }

    @ParameterizedTest
    @ValueSource(strings = {"上月搜索这个渠道的成交额，多少来自上海", "六月搜索的退款金额中有多少属于上海"})
    void combineTwoIndependentRestrictions(String question) {
        var q = parse(question);
        assertThat(q).isNotNull();
        assertThat(q.frame().filters())
                .containsEntry("channel", List.of("搜索"))
                .containsEntry("province", List.of("上海"));
        assertThat(q.query().filters().and()).hasSize(2);
        assertThat(
                        SpokenQuery.read(
                                question,
                                BASE,
                                SOURCE,
                                DemoModel.analyst("south", "华南"),
                                F.queries))
                .isNull();
    }

    @Test
    void exclusionIsAFilterNotArithmetic() {
        var q = parse("上月交易渠道日汇总的成交额中，去掉推荐的部分");
        assertThat(q).isNotNull();
        assertThat(q.frame().excluded()).containsEntry("channel", List.of("推荐"));
        assertThat(q.frame().filters()).isEmpty();
        assertThat(q.query().derived()).isEmpty();
        var expected =
                new JdbcTemplate(F.warehouse)
                        .queryForObject(
                                "SELECT SUM(pay_amount) FROM fct_trade_di WHERE dt BETWEEN ? AND ?"
                                        + " AND is_test_account=0 AND channel<>?",
                                BigDecimal.class,
                                LocalDate.of(2026, 11, 1),
                                LocalDate.of(2026, 11, 30),
                                "推荐");
        var actual = F.queries.execute(q.query(), USER).rows().getFirst().get("gmv");
        assertThat(new BigDecimal(actual.toString())).isEqualByComparingTo(expected);
    }

    @Test
    void currentRecordCountsRequireOneVisibleStateAndTheRightUnit() {
        var isolated = new AgentFixture();
        var jdbc = new JdbcTemplate(isolated.warehouse);
        jdbc.update("UPDATE fct_trade_di SET channel='处理中' WHERE channel='搜索'");
        var builder = BASE.toBuilder();
        var channel = BASE.dimension("channel").orElseThrow();
        builder.putDimension(
                new io.staffos.semantic.model.Dimension(
                        channel.key(),
                        "受理状态",
                        List.of(),
                        channel.domain(),
                        channel.type(),
                        channel.parent(),
                        List.of()));
        add(builder, "records", "工单数", "张", "is_test_account", AggFunction.COUNT);
        var model = builder.build();
        for (var start : List.of("目前", "所有", "截至目前", "当前", "现在", "全部")) {
            var u = SpokenQuery.read(start + "处理中的工单有多少张", model, SOURCE, USER, isolated.queries);
            assertThat(u).as(start).isNotNull();
            assertThat(u.query().time().allRecords()).isTrue();
            assertThat(u.query().filters().value()).isEqualTo("处理中");
        }
        for (var q : List.of("目前处理中的工单有多少人", "现在未知状态的工单有多少张", "当前处理中的工单有多少张按大区分组")) {
            assertThat(SpokenQuery.read(q, model, SOURCE, USER, isolated.queries)).as(q).isNull();
        }
        assertThat(BASE.metric("records")).isEmpty();
    }

    @Test
    void exclusionSuffixIsNotANewLookup() {
        var f = new AgentFixture();
        var jdbc = new JdbcTemplate(f.warehouse);
        jdbc.update("UPDATE fct_trade_di SET channel=? WHERE channel=?", "部分撤回", "推荐");
        var lookup = new EntityLookup(f.queries);
        var question = "上周成交额中，请剔除直播的部分";
        var found = lookup.within(question, BASE, List.of(), USER, Turn.NEW);
        assertThat(found.clarify()).isNull();
        var parsed = SpokenQuery.read(question, found.model(), SOURCE, USER, f.queries);
        assertThat(parsed.frame().excluded()).containsEntry("channel", List.of("直播"));
        var unknown = F.rules.parse("上月的成交额，按创作年代拆一下？", BASE, USER, Turn.NEW);
        assertThat(unknown).isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(((ParseOutcome.Clarify) unknown).question())
                .contains("创作年代")
                .doesNotContain("年代拆");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上月浙江这个渠道的成交额，多少来自上海",
                "上月直播这非渠道的成交额，多少来自上海",
                "上月福建的成交额，多少来自河北",
                "昨天直播的GMV，有多少来自未知",
                "昨天GMV中，扣除未定的部分",
                "昨日GMV中，扣除退款金额的部分",
                "7月2日到5日这三天GMV总计多少钱",
                "2月28日到2月29日这两天成交额合计多少钱",
                "9月20日到21日这两天GMV合计多少箱",
                "只报昨天下单数，不看已取消",
                "只看昨日GMV，不看金额"
            })
    void preserveRestrictionsOnUnclearRequests(String question) {
        assertThat(parse(question)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"票据,份,开立,注销,张", "装配,批,投入,完成,件"})
    void rowPredicatesRemainBeforeAggregation(String spec) {
        var parts = spec.split(",");
        var item = parts[0];
        var classifier = parts[1];
        var unit = parts[4];
        var input = parts[2] + unit + "数";
        var output = parts[3] + unit + "数";
        var builder = BASE.toBuilder();
        add(builder, "records", item + "数", classifier, "is_test_account", AggFunction.COUNT);
        add(builder, "inputs", input, unit, "order_cnt", AggFunction.SUM);
        add(builder, "outputs", output, unit, "pay_user_cnt", AggFunction.SUM);
        var model = builder.build();
        var exact =
                SpokenQuery.read(
                        "上月单笔" + input + "正好28" + unit + "的有多少" + classifier,
                        model,
                        SOURCE,
                        USER,
                        F.queries);
        assertThat(exact.frame().extra().rows()).extracting("op").containsExactly("eq");
        assertThat(
                        SpokenQuery.read(
                                "上月单笔" + input + "正好28元的有多少" + classifier,
                                model,
                                SOURCE,
                                USER,
                                F.queries))
                .isNull();
        var columns =
                SpokenQuery.read(
                        "请将上周" + output + "和" + input + "分开列出", model, SOURCE, USER, F.queries);
        assertThat(columns.frame().metrics()).containsExactly("outputs", "inputs");
        assertThat(SpokenQuery.read("上周" + output + "和未知费用分开列出", model, SOURCE, USER, F.queries))
                .isNull();
        var period =
                SpokenQuery.read(
                        "9月17日到9月20日这四天" + input + "总计多少" + unit, model, SOURCE, USER, F.queries);
        assertThat(period.frame().dates().end()).isEqualTo(LocalDate.of(2026, 9, 20));
        assertThat(
                        SpokenQuery.read(
                                "9月17日到9月20日这三天" + input + "总计多少" + unit,
                                model,
                                SOURCE,
                                USER,
                                F.queries))
                .isNull();
        var scope =
                SpokenQuery.read(
                        "昨天福建这个省份的" + output + "中，有多少来自搜索", model, SOURCE, USER, F.queries);
        assertThat(scope.frame().filters())
                .containsEntry("province", List.of("福建"))
                .containsEntry("channel", List.of("搜索"));
        assertThat(
                        SpokenQuery.read(
                                "昨天福建这个省份的" + output + "中，有多少来自未知", model, SOURCE, USER, F.queries))
                .isNull();
        var without = SpokenQuery.read("上周" + input + "中，请扣除上海的部分", model, SOURCE, USER, F.queries);
        assertThat(without.frame().excluded()).containsEntry("province", List.of("上海"));
        assertThat(SpokenQuery.read("上周" + input + "中，请扣除未知的部分", model, SOURCE, USER, F.queries))
                .isNull();
        var selected = SpokenQuery.read("只列出昨日" + item + "数，不看金额", model, SOURCE, USER, F.queries);
        assertThat(selected).isNotNull();
        assertThat(selected.frame().metrics()).containsExactly("records");
        assertThat(
                        SpokenQuery.read(
                                "只报昨天" + item + "数，不看" + item + "数",
                                model,
                                SOURCE,
                                USER,
                                F.queries))
                .isNull();
        var question =
                input + "为15" + unit + "并且" + output + "在8" + unit + "以上的，上周共有多少" + classifier;
        var q = SpokenQuery.read(question, model, SOURCE, USER, F.queries);
        assertThat(q).isNotNull();
        assertThat(q.query().having()).isNull();
        assertThat(q.frame().extra().rows()).extracting("op").containsExactly("eq", "gte");
        assertThat(q.frame().extra().rows())
                .extracting("field")
                .containsExactly("order_cnt", "pay_user_cnt");
        assertThat(q.frame().understood().toString()).contains("等于").doesNotContain("null");
        for (String invalid :
                List.of(
                        question.replace("并且", "或者"),
                        question.replace("8" + unit, "8元"),
                        question.replace(input, "虚构"),
                        question.replace(classifier, "公斤"))) {
            assertThat(SpokenQuery.read(invalid, model, SOURCE, USER, F.queries))
                    .as(invalid)
                    .isNull();
        }
    }

    private static void add(
            SemanticModel.Builder builder,
            String key,
            String name,
            String unit,
            String field,
            AggFunction fn) {
        var base = BASE.metric("order_cnt").orElseThrow();
        var c = BASE.caliber(base.defaultCaliber()).orElseThrow();
        var id = key + "@v1";
        builder.metrics(
                List.of(
                        new Metric(
                                key,
                                name,
                                List.of(),
                                "",
                                base.domain(),
                                base.type(),
                                unit,
                                base.format(),
                                base.polarity(),
                                id,
                                base.owner(),
                                List.of(),
                                null)));
        builder.calibers(
                List.of(
                        new MetricCaliber(
                                id,
                                key,
                                1,
                                SOURCE.key(),
                                new Aggregation(fn, field),
                                null,
                                null,
                                List.of(),
                                c.timeField(),
                                c.additivity(),
                                "",
                                null,
                                null,
                                c.status(),
                                c.approver(),
                                null,
                                null,
                                null,
                                null)));
    }
}
