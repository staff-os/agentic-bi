package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.result.Lineage;
import io.staffos.query.result.QueryResult;
import org.junit.jupiter.api.Test;

/** Verifies deterministic metric-caliber and field-level lineage extracted by the compiler. */
class LineageTraceTest {
    private static final QueryFixture F = QueryFixture.shared();

    private QueryResult run(String query, Scope scope) {
        return F.service.execute(Q.of(query), scope);
    }

    @Test
    void capturesMetricCaliberAndFieldLineageWithJoinAndRowPolicy() {
        String q =
                "{'metrics':['gmv'],'dimensions':['area'],"
                        + "'filters':{'field':'channel','op':'eq','value':'直播'},"
                        + "'time':{'range':{'relative':'last_week'},'compare':'wow'},"
                        + "'options':{'cache':'bypass'}}";
        QueryResult r = run(q, DemoModel.analyst("e_trace", "华东"));
        Lineage l = r.lineage();

        assertThat(l.metrics()).hasSize(1);
        Lineage.MetricTrace gmv = l.metrics().get(0);
        assertThat(gmv.key()).isEqualTo("gmv");
        assertThat(gmv.caliberId()).isEqualTo("gmv@v2");
        assertThat(gmv.role()).isEqualTo("PRIMARY");
        assertThat(gmv.table()).isEqualTo("fct_trade_di");
        assertThat(gmv.formula()).isEqualTo("SUM(pay_amount)");
        assertThat(gmv.summary()).contains("交易渠道日汇总").contains("支付金额");

        assertThat(l.fields())
                .anySatisfy(f -> {
                    assertThat(f.role()).isEqualTo("METRIC");
                    assertThat(f.table()).isEqualTo("fct_trade_di");
                    assertThat(f.column()).isEqualTo("pay_amount");
                    assertThat(f.rule()).contains("SUM(pay_amount)");
                })
                .anySatisfy(f -> {
                    assertThat(f.role()).isEqualTo("CALIBER_FILTER");
                    assertThat(f.column()).isEqualTo("is_test_account");
                    assertThat(f.rule()).contains("口径内置");
                })
                .anySatisfy(f -> {
                    assertThat(f.role()).isEqualTo("TIME");
                    assertThat(f.column()).isEqualTo("dt");
                    assertThat(f.rule()).contains("2026-12-07 ~ 2026-12-13").contains("对比期");
                })
                .anySatisfy(f -> {
                    assertThat(f.role()).isEqualTo("DIMENSION");
                    assertThat(f.fieldName()).isEqualTo("大区");
                    assertThat(f.table()).isEqualTo("dim_region");
                    assertThat(f.joinInfo()).contains("dim_region");
                })
                .anySatisfy(f -> {
                    assertThat(f.role()).isEqualTo("QUERY_FILTER");
                    assertThat(f.rule()).contains("直播").contains("本次提问过滤");
                })
                .anySatisfy(f -> {
                    assertThat(f.role()).isEqualTo("ROW_POLICY");
                    assertThat(f.rule()).contains("华东").contains("行级权限");
                });

        assertThat(l.rowFilters()).anyMatch(s -> s.contains("大区") && s.contains("华东"));
        assertThat(l.sqlParams()).isNotEmpty();

        Lineage masked = l.withoutSqlParams();
        assertThat(masked.sqlParams()).isEmpty();
        assertThat(masked.metrics()).hasSize(1);
        assertThat(masked.metrics().getFirst().formula()).isNull();
        assertThat(masked.fields())
                .allSatisfy(f -> {
                    assertThat(f.metricKeys()).containsExactly("gmv");
                    assertThat(f.column()).isEmpty();
                    assertThat(f.table()).isEmpty();
                    assertThat(f.joinInfo()).isNull();
                    assertThat(f.rule()).doesNotContain("pay_amount");
                });
    }

    @Test
    void capturesRatioNumeratorAndDenominatorFields() {
        QueryResult r =
                run(
                        "{'metrics':['pay_cvr'],'time':{'range':{'relative':'last_week'}}}",
                        DemoModel.admin("root"));
        Lineage l = r.lineage();

        assertThat(l.metrics()).hasSize(1);
        assertThat(l.metrics().get(0).formula()).contains("/");
        assertThat(l.fields().stream().filter(f -> "METRIC".equals(f.role())).toList())
                .hasSize(2)
                .anySatisfy(f -> assertThat(f.rule()).contains("分子"))
                .anySatisfy(f -> assertThat(f.rule()).contains("分母"));
    }

    @Test
    void keepsIndependentMeasuresAndSharedTimeSeparate() {
        Lineage l =
                run(
                                "{'metrics':['gmv','pay_cvr'],'derived':[{'name':'portion','expr':'share(gmv)'}],'time':{'range':{'relative':'last_week'}}}",
                                DemoModel.admin("root"))
                        .lineage();
        assertThat(l.metrics())
                .anySatisfy(m -> {
                    assertThat(m.role()).isEqualTo("DERIVED");
                    assertThat(m.inputs()).containsExactly("gmv");
                });
        assertThat(l.fields())
                .filteredOn(f -> "METRIC".equals(f.role()))
                .hasSize(3)
                .allSatisfy(f -> {
                    assertThat(f.metricKeys())
                            .containsExactly("求和".equals(f.operation()) ? "gmv" : "pay_cvr");
                });
        assertThat(l.fields())
                .filteredOn(f -> "TIME".equals(f.role()))
                .singleElement()
                .satisfies(f -> assertThat(f.metricKeys()).containsExactly("gmv", "pay_cvr"));
    }
}
