package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.result.QueryResult;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** Runs compiled queries against the H2 demo warehouse and checks numbers against raw SQL. */
class QueryExecutionTest {
    private static final QueryFixture F = QueryFixture.shared();
    private static final String LAST_WEEK = "'2026-12-07' AND '2026-12-13'";
    private final JdbcTemplate raw = new JdbcTemplate(F.dataSource);

    private QueryResult run(String query, Scope scope) {
        return F.service.execute(Q.of(query), scope);
    }

    private double rawDouble(String sql) {
        return raw.queryForObject(sql, Double.class);
    }

    private static double num(Map<String, Object> row, String col) {
        return ((Number) row.get(col)).doubleValue();
    }

    private static Consumer<Throwable> code(ErrorCode code) {
        return e -> assertThat(((BiException) e).code()).isEqualTo(code);
    }

    @Test
    void gmvUsesTheDefaultCaliberAndExcludesTestAccounts() {
        QueryResult r =
                run(
                        "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}",
                        DemoModel.admin("root"));
        double expected =
                rawDouble(
                        "SELECT SUM(pay_amount) FROM fct_trade_di WHERE is_test_account = 0 AND dt"
                                + " BETWEEN "
                                + LAST_WEEK);
        assertThat(num(r.rows().get(0), "gmv")).isCloseTo(expected, within(0.01));
        assertThat(r.lineage().calibers()).containsExactly("gmv@v2");
        assertThat(r.lineage().resolvedTime().start()).hasToString("2026-12-07");
    }

    @Test
    void rowPermissionsLimitWhatEachUserSees() {
        String q =
                "{'metrics':['gmv'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}},'options':{'cache':'bypass'}}";
        List<Object> east =
                run(q, DemoModel.analyst("e1", "华东")).rows().stream()
                        .map(x -> x.get("area"))
                        .toList();
        List<Object> south =
                run(q, DemoModel.analyst("s1", "华南")).rows().stream()
                        .map(x -> x.get("area"))
                        .toList();
        List<Object> all =
                run(q, DemoModel.admin("root")).rows().stream().map(x -> x.get("area")).toList();
        assertThat(east).containsExactly("华东");
        assertThat(south).containsExactly("华南");
        assertThat(all).containsExactly("华东", "华北", "华南");
        assertThat(
                        run(
                                        q,
                                        new Scope(
                                                "t1",
                                                "w1",
                                                "nobody",
                                                java.util.Set.of("analyst"),
                                                Map.of(),
                                                1))
                                .rows())
                .isEmpty();
    }

    @Test
    void permissionFingerprintKeepsCachesApart() {
        String q =
                "{'metrics':['gmv'],'dimensions':['area'],'time':{'range':{'relative':'last_n_days','n':14}}}";
        QueryResult first = run(q, DemoModel.analyst("e2", "华东"));
        QueryResult again = run(q, DemoModel.analyst("e2", "华东"));
        QueryResult other = run(q, DemoModel.analyst("s2", "华南"));
        assertThat(first.cached()).isFalse();
        assertThat(again.cached()).isTrue();
        assertThat(other.cached()).isFalse();
        assertThat(other.rows()).extracting(x -> x.get("area")).containsExactly("华南");
    }

    @Test
    void sensitiveFieldsNeedClearance() {
        assertThatThrownBy(() -> run("{'metrics':['gmv']}", DemoModel.guest("g")))
                .satisfies(code(ErrorCode.PERMISSION_DENIED));
        assertThat(run("{'metrics':['order_cnt']}", DemoModel.guest("g")).rows()).hasSize(1);
    }

    @Test
    void hiddenDomainsAreNotFoundAndNotAccessible() {
        assertThatThrownBy(() -> run("{'metrics':['stock_qty']}", DemoModel.analyst("a", "华东")))
                .satisfies(code(ErrorCode.PERMISSION_DENIED));
        assertThatThrownBy(() -> run("{'metrics':['库存量']}", DemoModel.analyst("a", "华东")))
                .satisfies(code(ErrorCode.UNKNOWN_FIELD));
    }

    @Test
    void theOutageShowsUpAsAWeekOnWeekDropInEastLiveStream() {
        QueryResult r =
                run(
                        "{'metrics':['gmv','pay_cvr'],'dimensions':['area','channel'],"
                                + "'time':{'range':{'relative':'last_week'},'compare':'wow'},"
                                + "'order_by':[{'field':'gmv_wow','desc':false}],'limit':3}",
                        DemoModel.admin("root"));
        Map<String, Object> worst = r.rows().get(0);
        assertThat(worst).containsEntry("area", "华东").containsEntry("channel", "直播");
        assertThat(num(worst, "gmv_wow")).isLessThan(-0.25);
        assertThat(num(worst, "pay_cvr_wow_diff")).isNegative();
        assertThat(r.truncated()).isTrue();
    }

    @Test
    void totalRowRecomputesRatiosInsteadOfAveragingThem() {
        QueryResult r =
                run(
                        "{'metrics':['pay_cvr','order_cnt'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}},"
                            + "'options':{'rollup':'total'}}",
                        DemoModel.admin("root"));
        double expected =
                rawDouble(
                        "SELECT CAST(SUM(pay_user_cnt) AS DOUBLE PRECISION) / SUM(visit_user_cnt)"
                                + " FROM fct_trade_di WHERE is_test_account = 0 AND dt BETWEEN "
                                + LAST_WEEK);
        double average =
                r.rows().stream().mapToDouble(x -> num(x, "pay_cvr")).average().orElseThrow();
        assertThat(num(r.total(), "pay_cvr")).isCloseTo(expected, within(1e-9));
        assertThat(Math.abs(average - expected)).isGreaterThan(1e-6);
        assertThat(num(r.total(), "order_cnt"))
                .isEqualTo(r.rows().stream().mapToDouble(x -> num(x, "order_cnt")).sum());
        assertThat(r.rowCount()).isEqualTo(3);
        assertThat(r.warnings()).anyMatch(w -> w.contains("pay_cvr"));
    }

    @Test
    void drillAcrossCombinesDatasetsWithoutFanOut() {
        QueryResult r =
                run(
                        "{'metrics':['gmv','stock_qty'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}}}",
                        DemoModel.supplyAnalyst("sa", "华东", "华南", "华北"));
        Map<String, Object> east = r.rows().get(0);
        double gmv =
                rawDouble(
                        "SELECT SUM(f.pay_amount) FROM fct_trade_di f JOIN dim_region r ON"
                                + " f.region_code = r.region_code WHERE r.area = '华东' AND"
                                + " f.is_test_account = 0 AND f.dt BETWEEN "
                                + LAST_WEEK);
        double stockOnSunday =
                rawDouble(
                        "SELECT SUM(i.stock_qty) FROM fct_inventory_di i JOIN dim_region r ON"
                                + " i.region_code = r.region_code WHERE r.area = '华东' AND i.dt ="
                                + " '2026-12-13'");
        assertThat(num(east, "gmv")).isCloseTo(gmv, within(0.01));
        assertThat(num(east, "stock_qty")).isEqualTo(stockOnSunday);
        assertThat(r.lineage().datasets()).containsExactly("ds_trade", "ds_inventory");
    }

    @Test
    void semiAdditiveTrendTakesEachPeriodsLastDay() {
        QueryResult r =
                run(
                        "{'metrics':['stock_qty'],'time':{'grain':'week','range':{'relative':'last_n_weeks','n':2}}}",
                        DemoModel.supplyAnalyst("sa", "华东", "华南", "华北"));
        assertThat(r.rows())
                .extracting(x -> x.get("period"))
                .containsExactly("2026-11-30", "2026-12-07");
        double dec6 =
                rawDouble("SELECT SUM(stock_qty) FROM fct_inventory_di WHERE dt = '2026-12-06'");
        assertThat(num(r.rows().get(0), "stock_qty")).isEqualTo(dec6);
    }

    @Test
    void synonymsAndValueAliasesBind() {
        QueryResult r =
                run(
                        "{'metrics':['成交额'],'dimensions':['渠道'],'filters':{'field':'大区','op':'eq','value':'east'},"
                            + "'time':{'range':{'relative':'last_week'}}}",
                        DemoModel.admin("root"));
        assertThat(r.columns()).extracting(c -> c.name()).containsExactly("channel", "gmv");
        assertThat(r.rows()).hasSize(4);
    }

    @Test
    void derivedHavingAndOrdering() {
        QueryResult r =
                run(
                        "{'metrics':['gmv','order_cnt'],'derived':[{'name':'aov','expr':'gmv /"
                            + " order_cnt'}],"
                            + "'dimensions':['province'],'having':{'field':'gmv','op':'gt','value':1000000},"
                            + "'time':{'range':{'relative':'last_week'}},'order_by':[{'field':'gmv','desc':true}]}",
                        DemoModel.admin("root"));
        assertThat(r.rows())
                .isNotEmpty()
                .allSatisfy(x -> assertThat(num(x, "gmv")).isGreaterThan(1_000_000));
        assertThat(r.rows())
                .extracting(x -> num(x, "gmv"))
                .isSortedAccordingTo((a, b) -> Double.compare(b, a));
        Map<String, Object> top = r.rows().get(0);
        assertThat(num(top, "aov"))
                .isCloseTo(num(top, "gmv") / num(top, "order_cnt"), within(1e-6));
    }

    @Test
    void sharesUseEveryGroupEvenWhenRowsAreFilteredOrCut() {
        String share =
                "{'metrics':['gmv'],'derived':[{'name':'gmv_share','expr':'share(gmv)'}],"
                        + "'dimensions':['channel'],'time':{'range':{'relative':'last_week'}},"
                        + "'order_by':[{'field':'gmv','desc':true}]";
        QueryResult all = run(share + "}", DemoModel.admin("root"));
        assertThat(all.rows().stream().mapToDouble(x -> num(x, "gmv_share")).sum())
                .isCloseTo(1, within(1e-9));
        double total = all.rows().stream().mapToDouble(x -> num(x, "gmv")).sum();
        assertThat(all.rows())
                .allSatisfy(x ->
                        assertThat(num(x, "gmv_share"))
                                .isCloseTo(num(x, "gmv") / total, within(1e-9)));
        assertThat(all.columns())
                .filteredOn(c -> c.name().equals("gmv_share"))
                .singleElement()
                .satisfies(c -> {
                    assertThat(c.label()).endsWith("占比");
                    assertThat(c.format()).isEqualTo("percent");
                    assertThat(c.unit()).isNull();
                });
        assertThat(all.warnings()).anyMatch(w -> w.contains("有权查看"));

        QueryResult cut =
                run(
                        share + ",'having':{'field':'gmv_share','op':'lt','value':0.9},'limit':1}",
                        DemoModel.admin("root"));
        assertThat(cut.rows()).hasSize(1);
        assertThat(num(cut.rows().get(0), "gmv_share"))
                .isCloseTo(num(all.rows().get(0), "gmv_share"), within(1e-9));
    }

    @Test
    void sharesByPeriodAddUpWithinEachPeriod() {
        QueryResult r =
                run(
                        "{'metrics':['gmv'],'derived':[{'name':'gmv_share','expr':'share(gmv)'}],"
                                + "'dimensions':['area'],"
                                + "'time':{'grain':'quarter','range':{'relative':'ytd'}}}",
                        DemoModel.admin("root"));
        Map<Object, Double> sums = new java.util.HashMap<>();
        r.rows().forEach(x -> sums.merge(x.get("period"), num(x, "gmv_share"), Double::sum));
        assertThat(sums).isNotEmpty();
        assertThat(sums.values()).allSatisfy(s -> assertThat(s).isCloseTo(1, within(1e-9)));
    }

    @Test
    void dailyAverageAndTopGroups() {
        QueryResult daily =
                run(
                        "{'metrics':['gmv'],'derived':[{'name':'gmv_daily','expr':'daily(gmv)'}],"
                                + "'time':{'range':{'relative':'last_week'}}}",
                        DemoModel.admin("root"));
        Map<String, Object> row = daily.rows().get(0);
        assertThat(num(row, "gmv_daily")).isCloseTo(num(row, "gmv") / 7, within(1e-6));

        String ranked =
                "{'metrics':['gmv'],'derived':[{'name':'top','expr':'rank_top(gmv)'},"
                    + "{'name':'avg_gap','expr':'vs_average(gmv)'}],'dimensions':['province'],"
                    + "'time':{'range':{'relative':'last_week'}},'order_by':[{'field':'gmv','desc':true}]";
        List<Map<String, Object>> all = run(ranked + "}", DemoModel.admin("root")).rows();
        List<Map<String, Object>> top =
                run(
                                ranked + ",'having':{'field':'top','op':'lt','value':0.3}}",
                                DemoModel.admin("root"))
                        .rows();
        assertThat(top).hasSize((int) Math.ceil(all.size() * 0.3));
        assertThat(top)
                .extracting(x -> x.get("province"))
                .isEqualTo(all.stream().limit(top.size()).map(x -> x.get("province")).toList());
        double mean = all.stream().mapToDouble(x -> num(x, "gmv")).average().orElseThrow();
        assertThat(all)
                .allSatisfy(x ->
                        assertThat(num(x, "avg_gap"))
                                .isCloseTo(num(x, "gmv") / mean - 1, within(1e-9)));
    }

    @Test
    void withoutGroupsPeriodsAreComparedWithEachOther() {
        String days =
                "{'metrics':['gmv'],'derived':[{'name':'gap','expr':'vs_average(gmv)'}],"
                        + "'time':{'grain':'day','range':{'relative':'last_week'}}";
        List<Map<String, Object>> all = run(days + "}", DemoModel.admin("root")).rows();
        double mean = all.stream().mapToDouble(x -> num(x, "gmv")).average().orElseThrow();
        assertThat(
                        run(
                                        days + ",'having':{'field':'gap','op':'gt','value':0}}",
                                        DemoModel.admin("root"))
                                .rows())
                .hasSize((int) all.stream().filter(x -> num(x, "gmv") > mean).count())
                .isNotEmpty();
    }

    @Test
    void calculationsRejectMetricsThatDoNotAddUp() {
        for (String expr : List.of("share(pay_cvr)", "vs_average(pay_cvr)", "daily(pay_cvr)")) {
            assertThatThrownBy(() ->
                            run(
                                    "{'metrics':['pay_cvr'],'derived':[{'name':'x','expr':'"
                                            + expr
                                            + "'}]}",
                                    DemoModel.admin("root")))
                    .satisfies(code(ErrorCode.INVALID_QUERY))
                    .hasMessageContaining("不能相加");
        }
        for (String expr : List.of("daily(stock_qty)", "median(gmv)", "share(order_cnt)")) {
            assertThatThrownBy(() ->
                            run(
                                    "{'metrics':['gmv','stock_qty'],'derived':[{'name':'x','expr':'"
                                            + expr
                                            + "'}]}",
                                    DemoModel.admin("root")))
                    .satisfies(code(ErrorCode.INVALID_QUERY));
        }
    }

    @Test
    void errorsCarryStructuredDetails() {
        assertThatThrownBy(() -> run("{'metrics':['gmvv']}", DemoModel.admin("root")))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> {
                            assertThat(e.code()).isEqualTo(ErrorCode.UNKNOWN_FIELD);
                            assertThat(e.details()).containsKey("suggestions");
                        });
        assertThatThrownBy(() ->
                        run(
                                "{'metrics':[{'metric':'pay_cvr','caliber':'pay_cvr@v1'},{'metric':'pay_cvr'}]}",
                                DemoModel.admin("root")))
                .satisfies(code(ErrorCode.CALIBER_CONFLICT));
        assertThatThrownBy(() ->
                        run(
                                "{'metrics':['stock_qty'],'dimensions':['channel']}",
                                DemoModel.admin("root")))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> {
                            assertThat(e.code()).isEqualTo(ErrorCode.INCOMPATIBLE_GRAIN);
                            assertThat(e.details()).containsKey("availableDimensions");
                        });
        assertThatThrownBy(() -> run("{'metrics':['gmv'],'limit':50000}", DemoModel.admin("root")))
                .satisfies(code(ErrorCode.RESULT_TOO_LARGE));
        assertThatThrownBy(() ->
                        run(
                                "{'metrics':['gmv'],'derived':[{'name':'x','expr':'gmv; DROP'}]}",
                                DemoModel.admin("root")))
                .satisfies(code(ErrorCode.INVALID_QUERY));
        assertThatThrownBy(() ->
                        run(
                                "{'metrics':['gmv'],'order_by':[{'field':'nope'}]}",
                                DemoModel.admin("root")))
                .satisfies(code(ErrorCode.INVALID_QUERY));
    }

    @Test
    void fullResultsBelongToTheirOwner() {
        QueryResult r =
                run(
                        "{'metrics':['gmv'],'dimensions':['province'],'time':{'range':{'relative':'last_week'}}}",
                        DemoModel.analyst("owner", "华东"));
        assertThat(F.service.result(r.resultId(), DemoModel.analyst("owner", "华东")).rows())
                .hasSize(3);
        assertThatThrownBy(() -> F.service.result(r.resultId(), DemoModel.analyst("other", "华东")))
                .satisfies(code(ErrorCode.PERMISSION_DENIED));
    }
}
