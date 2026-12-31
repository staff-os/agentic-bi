package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.staffos.agent.nlq.SpokenQuery;
import io.staffos.common.BiException;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.NonAdditiveSpec;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RowCostTest {
    @Test
    void weightedPriceUsesOnlyRowsWithBothInputsAndNeverMixesPackageUnits() {
        var f = new AgentFixture();
        var scope = DemoModel.steward("pricing");
        var model =
                f.semantics.update(b -> {
                    BusinessMeasuresTest.add(
                            b, "units", "交付件数", "件", "visit_user_cnt", AggFunction.SUM);
                    BusinessMeasuresTest.add(
                            b, "rate_per_item", "采购单价", "元/件", "pay_user_cnt", AggFunction.AVG);
                    BusinessMeasuresTest.add(
                            b, "cartons", "包装箱数", "箱", "visit_user_cnt", AggFunction.SUM);
                    return b;
                });
        var ds = model.dataset("ds_trade").orElseThrow();
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(f.warehouse);
        jdbc.update("delete from fct_trade_di");
        for (var row :
                List.of(
                        new Integer[] {1, 8},
                        new Integer[] {3, 4},
                        new Integer[] {100, null},
                        new Integer[] {null, 500},
                        new Integer[] {0, 777})) {
            jdbc.update(
                    "insert into"
                        + " fct_trade_di(dt,region_code,channel,visit_user_cnt,pay_user_cnt,is_test_account)"
                        + " select '2026-12-14', min(region_code),'现场',?,?,0 from dim_region where"
                        + " area='华东'",
                    row[0],
                    row[1]);
        }
        var cost = SpokenQuery.read("昨天逐行交付件数乘以采购单价后汇总", model, ds, scope, f.queries);
        assertThat(cost).isNotNull();
        var money = f.queries.execute(cost.query(), scope);
        assertThat(((Number) money.rows().getFirst().get("projected_measure")).doubleValue())
                .isEqualTo(20);
        assertThat(money.columns().getFirst().unit()).isEqualTo("元");
        var average = SpokenQuery.read("昨天采购单价的加权平均值，按交付件数加权", model, ds, scope, f.queries);
        assertThat(average).isNotNull();
        var actual = f.queries.execute(average.query(), scope);
        assertThat(((Number) actual.rows().getFirst().get("projected_measure")).doubleValue())
                .isEqualTo(5);
        assertThat(actual.columns().getFirst().unit()).isEqualTo("元/件");
        assertThat(actual.lineage().queryFingerprint())
                .isNotEqualTo(money.lineage().queryFingerprint());
        assertThat(actual.lineage().metrics())
                .extracting(m -> m.key())
                .containsExactly("units", "rate_per_item");
        assertThat(SpokenQuery.read("昨天采购单价的加权平均值，按包装箱数加权", model, ds, scope, f.queries)).isNull();
        assertThat(SpokenQuery.read("昨天逐行包装箱数乘以采购单价求和", model, ds, scope, f.queries)).isNull();
        for (var entry : List.of(new int[] {13, -1}, new int[] {12, 0})) {
            jdbc.update(
                    "insert into"
                        + " fct_trade_di(dt,region_code,channel,visit_user_cnt,pay_user_cnt,is_test_account)"
                        + " select ?, min(region_code),'现场',?,30,0 from dim_region where area='华东'",
                    java.time.LocalDate.of(2026, 12, entry[0]),
                    entry[1]);
            var parsed =
                    SpokenQuery.read(
                            "12月" + entry[0] + "日采购单价加权平均，权重为交付件数", model, ds, scope, f.queries);
            assertThat(parsed).isNotNull();
            assertThat(
                            f.queries
                                    .execute(parsed.query(), scope)
                                    .rows()
                                    .getFirst()
                                    .get("projected_measure"))
                    .isNull();
        }
    }

    @Test
    void pricesAreAppliedBeforeAggregationWithScopeAndUnitConversion() {
        var f = new AgentFixture();
        var scope = DemoModel.analyst("priced", "华东");
        var model =
                f.semantics.update(b -> {
                    BusinessMeasuresTest.add(
                            b, "mass_value", "材料重量", "克", "visit_user_cnt", AggFunction.SUM);
                    BusinessMeasuresTest.add(
                            b, "unit_value", "原材单价", "元/公斤", "pay_user_cnt", AggFunction.AVG);
                    BusinessMeasuresTest.add(
                            b, "unpriced", "进货价", "元", "pay_user_cnt", AggFunction.AVG);
                    BusinessMeasuresTest.add(
                            b, "distance", "运输距离", "公里", "visit_user_cnt", AggFunction.SUM);
                    return b;
                });
        var ds = model.dataset("ds_trade").orElseThrow();
        var parsed = SpokenQuery.read("上周逐行材料重量乘以原材单价后求和", model, ds, scope, f.queries);
        assertThat(parsed).isNotNull();
        var q = parsed.query();
        var actual = f.queries.execute(q, scope);
        var reference =
                new JdbcQueryExecutor(Map.of("warehouse", f.warehouse))
                        .execute(
                                "warehouse",
                                "SELECT SUM(f.pay_user_cnt * 1.0 * f.visit_user_cnt / 1000) AS"
                                    + " expected_cost FROM fct_trade_di f JOIN dim_region r ON"
                                    + " f.region_code=r.region_code WHERE r.area=? AND f.dt BETWEEN"
                                    + " '2026-12-07' AND '2026-12-13'",
                                List.of("华东"),
                                Duration.ofSeconds(5),
                                1);
        assertThat(actual.columns().getFirst().unit()).isEqualTo("元");
        assertThat(actual.lineage().fields())
                .filteredOn(field -> field.role().equals("METRIC"))
                .extracting(field -> field.fieldKey())
                .containsExactlyInAnyOrder("visit_user_cnt", "pay_user_cnt");
        assertThat(actual.lineage().metrics())
                .extracting(m -> m.key())
                .containsExactly("mass_value", "unit_value");
        assertThat(f.queries.mayReplay(actual.lineage(), scope)).isTrue();
        assertThat(((Number) actual.rows().getFirst().get("projected_measure")).doubleValue())
                .isCloseTo(
                        ((Number) reference.rows().getFirst().get("expected_cost")).doubleValue(),
                        within(0.000001));
        for (String text :
                List.of("上周逐行材料重量乘以进货价后求和", "上周逐行运输距离乘以原材单价后求和", "上周逐行材料重量乘以原材单价除以100后求和")) {
            assertThat(SpokenQuery.read(text, model, ds, scope, f.queries)).as(text).isNull();
        }
        var tampered =
                new SemanticQuery(
                        q.version(),
                        q.dataset(),
                        List.of(
                                new SemanticQuery.MetricRef(
                                        "mass_value",
                                        null,
                                        null,
                                        new SemanticQuery.Projection(
                                                "row_cost", "visit_user_cnt", "unit_value"))),
                        q.derived(),
                        q.dimensions(),
                        q.filters(),
                        q.having(),
                        q.time(),
                        q.orderBy(),
                        q.limit(),
                        q.options());
        assertThatThrownBy(() -> f.queries.execute(tampered, scope))
                .isInstanceOf(BiException.class);
        // 数量或单价取快照时，逐行相乘没有对应的窗口，必须拒绝
        for (String key : List.of("mass_value", "unit_value")) {
            var original =
                    model.caliber(
                                    java.util.Objects.requireNonNull(
                                            model.metric(key).orElseThrow().defaultCaliber()))
                            .orElseThrow();
            f.semantics.update(b -> b.putCaliber(windowed(original)));
            assertThatThrownBy(() -> f.queries.execute(q, scope))
                    .as(key)
                    .isInstanceOf(BiException.class)
                    .hasMessageContaining("请确认同一行上的数量");
            f.semantics.update(b -> b.putCaliber(original));
        }
        assertThat(f.queries.execute(q, scope).rows()).isEqualTo(actual.rows());
    }

    private static MetricCaliber windowed(MetricCaliber c) {
        return new MetricCaliber(
                c.id(),
                c.metric(),
                c.version(),
                c.dataset(),
                c.aggregation(),
                c.numerator(),
                c.denominator(),
                c.filters(),
                c.timeField(),
                c.additivity(),
                c.scenario(),
                c.effectiveFrom(),
                c.effectiveTo(),
                c.status(),
                c.approver(),
                c.expression(),
                c.replaces(),
                new NonAdditiveSpec("dt", NonAdditiveSpec.WindowChoice.MAX, List.of("channel")),
                null);
    }
}
