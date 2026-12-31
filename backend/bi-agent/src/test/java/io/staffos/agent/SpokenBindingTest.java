package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.SpokenQuery;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** 在原始记录中分别制造空值、真零、非零，独立对照同日的完整计数。 */
class SpokenBindingTest {
    private static final Scope USER = DemoModel.steward("reader");
    private static final AgentFixture F = new AgentFixture();
    private static final SemanticModel MODEL =
            F.semantics.update(b -> {
                var ds = F.semantics.current(USER).dataset("ds_trade").orElseThrow();
                b.putDataset(labels(ds, "作业时长（分钟）", "加工重量_公斤"));
                add(b, "jobs", "作业记录数", "条", "dt", AggFunction.COUNT);
                add(b, "duration", "平均作业时长", "分钟", "visit_user_cnt", AggFunction.AVG);
                add(b, "weight", "加工重量", "公斤", "pay_user_cnt", AggFunction.SUM);
                return b;
            });

    @Test
    void editsPreserveTheSourceAndAllConditionsOrStopTogether() {
        var base =
                SpokenQuery.read(
                        "昨天作业时长没填的作业记录有多少条",
                        MODEL,
                        MODEL.dataset("ds_trade").orElseThrow(),
                        USER,
                        F.queries);
        assertThat(base).isNotNull();
        var ds = MODEL.dataset("ds_trade").orElseThrow();
        var next = new QueryEdits(base.query(), ds, MODEL, F.queries, USER).apply("改为上周，只看加工重量不为零");
        assertThat(next).isNotNull();
        assertThat(next.time().range().relative()).isEqualTo("last_week");
        assertThat(next.filters().leaves())
                .containsExactly(
                        base.query().filters(),
                        io.staffos.query.protocol.FilterNode.leaf("pay_user_cnt", "ne", 0));
        F.queries.execute(next, USER);
        assertThat(new QueryEdits(next, ds, MODEL, F.queries, USER).apply("改为上月，只看作业时长非空"))
                .isNull();
        assertThat(base.query().filters().isLeaf()).isTrue();
    }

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
                        Polarity.NEUTRAL,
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

    private static Dataset labels(Dataset ds, String first, String second) {
        var fields =
                ds.fields().stream()
                        .map(f -> {
                            String label =
                                    switch (f.key()) {
                                        case "visit_user_cnt" -> first;
                                        case "pay_user_cnt" -> second;
                                        default -> f.description();
                                    };
                            return new Dataset.DatasetField(
                                    f.key(),
                                    f.expr(),
                                    f.dataType(),
                                    f.semanticType(),
                                    f.sensitivity(),
                                    f.dimension(),
                                    label,
                                    f.uses(),
                                    f.inputs());
                        })
                        .toList();
        return new Dataset(
                ds.key(),
                ds.name(),
                ds.domain(),
                ds.type(),
                ds.grain(),
                ds.dataSource(),
                ds.baseTable(),
                ds.baseAlias(),
                ds.joins(),
                ds.timeField(),
                ds.freshnessSla(),
                fields,
                ds.baseSql(),
                ds.family(),
                List.of());
    }

    private static ParseOutcome.Understood parse(String text) {
        return SpokenQuery.read(
                text, MODEL, MODEL.dataset("ds_trade").orElseThrow(), USER, F.queries);
    }

    @Test
    void rawComparisonsPrecedeTotalsAndRespectBothDimensions() {
        var query = parse("上周华南、作业时长至少两分钟的直播，共加工了多少公斤");
        assertThat(query).isNotNull();
        assertThat(query.frame().filters())
                .containsEntry("area", List.of("华南"))
                .containsEntry("channel", List.of("直播"));
        assertThat(query.query().having()).isNull();
        assertThat(query.frame().extra().rows())
                .extracting("field")
                .containsExactly("visit_user_cnt");
        assertThat(query.frame().extra().rows()).extracting("op").containsExactly("gte");
        assertThat(query.frame().metrics()).containsExactly("weight");
        assertThat(parse("上周华南、作业时长至少两小时的直播，共加工了多少公斤")).isNull();
        assertThat(parse("上周华南、作业时长至少两分钟的华东，共加工了多少公斤")).isNull();
        assertThat(parse("上周华南、作业时长至少两分钟的直播，共丢弃了多少公斤")).isNull();
    }

    @Test
    void aggregationDoesNotTurnTheMemberClassifierIntoAMeasureUnit() {
        var pair = parse("上月只看福建和江苏两处省份，成交额加起来多少元");
        assertThat(pair).isNotNull();
        assertThat(pair.frame().dimensions()).isEmpty();
        assertThat(pair.frame().filters().get("province")).containsExactly("福建", "江苏");
        var action = parse("上月直播和搜索这两种渠道一共加工了多少公斤");
        assertThat(action).isNotNull();
        assertThat(action.frame().filters().get("channel")).containsExactly("直播", "搜索");
        assertThat(parse("上月只看福建和江苏三处省份，成交额加起来多少元")).isNull();
        assertThat(parse("上月直播和搜索这两种渠道一共加工了多少件")).isNull();
    }

    private static long count(String text) {
        var parsed = parse(text);
        assertThat(parsed).as(text).isNotNull();
        var result = F.queries.execute(parsed.query(), USER);
        return ((Number) result.rows().getFirst().get("jobs")).longValue();
    }

    @Test
    void distinctNullZeroAndPresentRows() {
        var jdbc = new JdbcTemplate(F.warehouse);
        LocalDate date = LocalDate.of(2026, 12, 4);
        jdbc.update(
                "UPDATE fct_trade_di SET visit_user_cnt = CASE WHEN channel='直播' THEN NULL WHEN"
                        + " channel='搜索' THEN 0 ELSE 8 END WHERE dt=?",
                date);
        long total =
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM fct_trade_di WHERE dt=?", Long.class, date);
        long zeros =
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM fct_trade_di WHERE dt=? AND visit_user_cnt=0",
                        Long.class,
                        date);
        long missing =
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM fct_trade_di WHERE dt=? AND visit_user_cnt IS NULL",
                        Long.class,
                        date);
        assertThat(missing).isPositive();
        assertThat(zeros).isPositive();
        assertThat(count("12月4日作业时长为空的作业记录有几条")).isEqualTo(missing);
        assertThat(count("12月4日有多少作业记录没有登记作业时长")).isEqualTo(missing);
        assertThat(count("十二月四号作业时长（分钟）有值的作业记录有多少条，零也要算")).isEqualTo(total - missing);
        assertThat(count("12月4日有几条作业记录的作业时长为零分钟")).isEqualTo(zeros);
        assertThat(count("12月4日作业时长不为零的作业记录有几条")).isEqualTo(total - missing - zeros);
        assertThat(count("12月4日至4日作业时长没填的记录有多少条")).isEqualTo(missing);
    }

    @Test
    void dayBeforeMonthAndUnderscoreLabels() {
        var q = parse("11月17日加工重量未填的记录有多少条");
        assertThat(q).isNotNull();
        assertThat(q.query().filters().field()).isEqualTo("pay_user_cnt");
        assertThat(q.frame().dates().start()).isEqualTo(LocalDate.of(2026, 11, 17));
        assertThat(q.frame().dates().end()).isEqualTo(q.frame().dates().start());
    }

    @Test
    void emptyAllAndNoRecordsAreSeparateChecks() {
        var jdbc = new JdbcTemplate(F.warehouse);
        var empty = LocalDate.of(2026, 12, 6);
        var complete = empty.plusDays(1);
        var none = complete.plusDays(1);
        long rows = jdbc.update("UPDATE fct_trade_di SET visit_user_cnt=NULL WHERE dt=?", empty);
        long present = jdbc.update("UPDATE fct_trade_di SET visit_user_cnt=0 WHERE dt=?", complete);
        jdbc.update("DELETE FROM fct_trade_di WHERE dt=?", none);
        assertThat(rows).isPositive();
        assertThat(present).isPositive();
        assertThat(count("12月6日作业时长是零分钟的记录有几条")).isZero();
        assertThat(count("12月6日作业时长为空的记录有几条")).isEqualTo(rows);
        assertThat(count("12月7日作业时长没有登记的记录有几条")).isZero();
        assertThat(count("12月7日作业时长为0分钟的记录有几条")).isEqualTo(present);
        assertThat(count("12月8日作业时长有值的记录有多少条")).isZero();
        assertThat(count("12月8日作业时长缺失的记录有几条")).isZero();
        assertThat(count("12月6日到12月8日作业时长为空的记录有几条")).isEqualTo(rows);
    }

    @Test
    void dictionaryNameCanOnlyUseMatchingUnits() {
        var ds = MODEL.dataset("ds_trade").orElseThrow();
        var named = labels(ds, "q7：反应周期（分钟）", "产出重量_公斤");
        var p = SpokenQuery.read("昨天反应周期有值的记录有几条", MODEL, named, USER, F.queries);
        assertThat(p.query().filters().field()).isEqualTo("visit_user_cnt");
        assertThat(SpokenQuery.read("昨天反应周期等于零秒的记录有几条", MODEL, named, USER, F.queries)).isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "昨天平均作业时长没填的记录有几条",
                "昨天作业时长（小时）未填的记录有几条",
                "昨天作业时长为零秒的记录有几条",
                "昨天作业时长未填的记录有几条，零也要算",
                "昨天未填的记录有几条",
                "2月30日作业时长为空的记录有几条",
                "昨天作业时长为空的记录有几件",
                "昨天有多少作业记录因故没有登记作业时长"
            })
    void refuseUnsafeSubstitutions(String q) {
        assertThat(parse(q)).isNull();
    }

    @Test
    void ambiguousFieldsAndWrongUnits() {
        var ds = MODEL.dataset("ds_trade").orElseThrow();
        var both = labels(ds, "作业时长（分钟）", "作业时长（小时）");
        assertThat(SpokenQuery.read("上周作业时长有值的记录有多少条", MODEL, both, USER, F.queries)).isNull();
        var conflict = labels(ds, "作业时长（天）", "加工重量");
        assertThat(SpokenQuery.read("昨天作业时长有值的记录有几条", MODEL, conflict, USER, F.queries)).isNull();
    }

    @Test
    void oneSetWithTwoAuthorizedMembers() {
        for (String word : List.of("两处", "两家", "2个", "二项")) {
            var q = parse("上周把福建和江苏合并为一组，" + word + "合计多少元成交额");
            assertThat(q).as(word).isNotNull();
            assertThat(q.frame().dimensions()).isEmpty();
            assertThat(q.frame().filters().get("province")).containsExactly("福建", "江苏");
        }
        assertThat(parse("上周把福建和福建省合并为一组，两处合计多少元成交额")).isNull();
        assertThat(parse("昨天将直播和华东合成一组，这两类合起来有多少元成交额")).isNull();
        assertThat(parse("昨天将直播和搜索合成一组，这两类合起来有多少件成交额")).isNull();
        assertThat(parse("昨天将直播和搜索合成一组，这五类合起来有多少元成交额")).isNull();
    }
}
