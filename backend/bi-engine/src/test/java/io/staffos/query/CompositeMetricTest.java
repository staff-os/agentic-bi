package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.staffos.query.demo.DemoModel;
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
import org.springframework.jdbc.core.JdbcTemplate;

/** Composite metrics compute from their inputs, also in totals and period comparisons. */
class CompositeMetricTest {
    private static final QueryFixture F =
            new QueryFixture(
                    io.staffos.query.acl.DatasetPolicies.NONE, CompositeMetricTest::withAov);
    private static final String LAST_WEEK = "'2026-12-07' AND '2026-12-13'";
    private static final String WEEK_BEFORE = "'2026-11-30' AND '2026-12-06'";
    private final JdbcTemplate raw = new JdbcTemplate(F.dataSource);

    static SemanticModel withAov(SemanticModel m) {
        return m.toBuilder()
                .putMetric(
                        new Metric(
                                "aov",
                                "客单价",
                                List.of("平均订单金额"),
                                "每笔订单的平均支付金额",
                                "trade",
                                MetricType.COMPOSITE,
                                "CNY",
                                "currency",
                                Polarity.HIGHER_BETTER,
                                "aov@v1",
                                "sam",
                                List.of("gmv", "order_cnt"),
                                null))
                .putCaliber(
                        new MetricCaliber(
                                "aov@v1",
                                "aov",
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
                                "ada",
                                "gmv / order_cnt",
                                null,
                                null,
                                null))
                .build();
    }

    private double ratio(String area, String range) {
        String where =
                "is_test_account = 0 AND dt BETWEEN "
                        + range
                        + (area == null
                                ? ""
                                : " AND region_code IN (SELECT region_code FROM dim_region WHERE"
                                        + " area = '"
                                        + area
                                        + "')");
        Double gmv =
                raw.queryForObject(
                        "SELECT SUM(pay_amount) FROM fct_trade_di WHERE " + where, Double.class);
        Double orders =
                raw.queryForObject(
                        "SELECT SUM(order_cnt) FROM fct_trade_di WHERE " + where, Double.class);
        return gmv / orders;
    }

    private static double num(Map<String, Object> row, String col) {
        return ((Number) row.get(col)).doubleValue();
    }

    @Test
    void computesFromItsInputsWithoutShowingThem() {
        QueryResult r =
                F.service.execute(
                        Q.of("{'metrics':['aov'],'time':{'range':{'relative':'last_week'}}}"),
                        DemoModel.admin("root"));
        assertThat(r.columns()).extracting(c -> c.name()).containsExactly("aov");
        assertThat(num(r.rows().get(0), "aov")).isCloseTo(ratio(null, LAST_WEEK), within(0.001));
        assertThat(r.lineage().calibers()).containsExactly("aov@v1", "gmv@v2", "order_cnt@v1");
    }

    @Test
    void totalsAndComparisonsRecomputeTheRatio() {
        QueryResult r =
                F.service.execute(
                        Q.of(
                                "{'metrics':['aov','gmv'],'dimensions':['area'],"
                                    + "'time':{'range':{'relative':'last_week'},'compare':['wow']},"
                                    + "'options':{'rollup':'total','cache':'bypass'}}"),
                        DemoModel.admin("root"));
        Map<String, Object> south =
                r.rows().stream().filter(x -> "华南".equals(x.get("area"))).findFirst().orElseThrow();
        assertThat(num(south, "aov")).isCloseTo(ratio("华南", LAST_WEEK), within(0.001));
        assertThat(num(south, "aov_wow_prev")).isCloseTo(ratio("华南", WEEK_BEFORE), within(0.001));
        assertThat(num(south, "aov_wow_diff"))
                .isCloseTo(ratio("华南", LAST_WEEK) - ratio("华南", WEEK_BEFORE), within(0.001));
        Map<String, Object> total = java.util.Objects.requireNonNull(r.total());
        assertThat(num(total, "aov")).isCloseTo(ratio(null, LAST_WEEK), within(0.001));
    }

    @Test
    void rowPermissionsApplyToTheInputs() {
        QueryResult r =
                F.service.execute(
                        Q.of(
                                "{'metrics':['aov'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}},"
                                    + "'options':{'cache':'bypass'}}"),
                        DemoModel.analyst("e1", "华东"));
        assertThat(r.rows()).extracting(x -> x.get("area")).containsExactly("华东");
        assertThat(num(r.rows().get(0), "aov")).isCloseTo(ratio("华东", LAST_WEEK), within(0.001));
    }

    @Test
    void canBeSortedAndFilteredByValue() {
        QueryResult r =
                F.service.execute(
                        Q.of(
                                "{'metrics':['aov'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}},"
                                    + "'having':{'field':'客单价','op':'gt','value':0},"
                                    + "'order_by':[{'field':'aov','desc':true}],'options':{'cache':'bypass'}}"),
                        DemoModel.admin("root"));
        List<Double> values = r.rows().stream().map(x -> num(x, "aov")).toList();
        assertThat(values).hasSize(3).isSortedAccordingTo((a, b) -> Double.compare(b, a));
    }
}
