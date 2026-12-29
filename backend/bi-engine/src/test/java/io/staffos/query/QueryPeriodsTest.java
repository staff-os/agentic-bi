package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.query.compile.QueryPeriods;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.TimeSpec;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;

class QueryPeriodsTest {
    private static final QueryFixture F = QueryFixture.shared();
    private static final io.staffos.common.Scope ROOT = DemoModel.admin("chief");

    @ParameterizedTest
    @CsvSource({
        "grain, day, 2026-12-01, 2026-12-14",
        "grain, week, 2026-10-19, 2026-12-13",
        "grain, month, 2025-12-01, 2026-11-30",
        "grain, quarter, 2025-01-01, 2025-12-31",
        "grain, year, 2023-01-01, 2025-12-31",
        "compare, dod, 2026-12-14, 2026-12-14",
        "compare, wow, 2026-12-07, 2026-12-13",
        "compare, mom, 2026-11-01, 2026-11-30",
        "compare, yoy, 2026-11-01, 2026-11-30"
    })
    void completePeriods(String key, String value, String start, String end) {
        var c =
                F.service.compile(
                        Q.of("{'metrics':['gmv'],'time':{'" + key + "':'" + value + "'}}"), ROOT);
        assertThat(c.resolvedTime().start()).hasToString(start);
        assertThat(c.resolvedTime().end()).hasToString(end);
        assertThat(c.warnings()).anyMatch(w -> w.startsWith("默认时间"));
    }

    @Test
    void explicitTimeAndCacheProvenance() {
        var ask = Q.of("{'metrics':['gmv','order_cnt','pay_cvr']}");
        var auto = F.service.answer(ask, ROOT);
        assertThat(auto.effective().time().range().relative()).isEqualTo("this_month");
        assertThat(auto.result().lineage().resolvedTime().start()).hasToString("2026-12-01");
        assertThat(auto.result().lineage().resolvedTime().end()).hasToString("2026-12-15");
        var explicit = F.service.execute(auto.effective(), ROOT);
        assertThat(explicit.rows()).isEqualTo(auto.result().rows());
        assertThat(explicit.warnings()).noneMatch(w -> w.startsWith("默认时间"));
        assertThat(F.service.execute(ask, ROOT).warnings()).anyMatch(w -> w.startsWith("默认时间"));
        assertThatThrownBy(
                        () -> F.time.resolve(new TimeSpec(null, null, null, List.of(), null, null)))
                .isInstanceOf(BiException.class);
    }

    @Test
    void tenantDefaultsAndConflicts() {
        var compiler =
                new SemanticCompiler(
                        F.permissions,
                        F.time,
                        new QueryPeriods(
                                Map.of(
                                        "t1",
                                        Map.of(
                                                "gmv",
                                                QueryPeriods.Period.LAST_MONTH,
                                                "order_cnt",
                                                QueryPeriods.Period.THIS_WEEK,
                                                "pay_cvr",
                                                QueryPeriods.Period.ASK))));
        var limits = new SemanticCompiler.Limits(100, 300, false);
        var model = F.semantics.current(ROOT);
        var c = compiler.compile(Q.of("{'metrics':['gmv']}"), model, ROOT, limits);
        assertThat(c.resolvedTime().start()).hasToString("2026-11-01");
        for (String q :
                List.of(
                        "{'metrics':['gmv','order_cnt']}",
                        "{'metrics':['pay_cvr']}",
                        "{'metrics':['gmv','stock_qty']}",
                        "{'metrics':['gmv'],'time':{'compare':'pop'}}")) {
            assertThatThrownBy(() -> compiler.compile(Q.of(q), model, ROOT, limits))
                    .isInstanceOf(BiException.class)
                    .hasMessageContaining("时间范围");
        }
        assertThat(
                        compiler.compile(
                                        Q.of(
                                                "{'metrics':['gmv','stock_qty'],'time':{'range':'last_week'}}"),
                                        model,
                                        ROOT,
                                        limits)
                                .resolvedTime()
                                .start())
                .hasToString("2026-12-07");
    }

    @Test
    void tenantCalendarHasBoundariesAndDoesNotAffectAnotherTenant() {
        assertThatThrownBy(() -> new QueryPeriods(Map.of(), Map.of("t1", 0)))
                .isInstanceOf(IllegalArgumentException.class);
        var policy =
                new QueryPeriods(
                        Map.of("t1", Map.of("gmv", QueryPeriods.Period.YESTERDAY)),
                        Map.of("t1", 10));
        var compiler = new SemanticCompiler(F.permissions, F.time, policy);
        var limits = new SemanticCompiler.Limits(100, 300, false);
        var model = F.semantics.current();
        var second = new io.staffos.common.Scope("t2", "w1", "chief", ROOT.roles(), Map.of(), 3);
        var sales = Q.of("{'metrics':['gmv']}");
        assertThat(compiler.compile(sales, model, ROOT, limits).resolvedTime().start())
                .hasToString("2026-12-14");
        assertThat(compiler.compile(sales, model, second, limits).resolvedTime().start())
                .hasToString("2026-12-01");
        var orders = Q.of("{'metrics':['order_cnt']}");
        assertThat(compiler.compile(orders, model, ROOT, limits).resolvedTime().start())
                .hasToString("2026-12-06");
        assertThat(compiler.compile(orders, model, second, limits).resolvedTime().start())
                .hasToString("2026-12-01");
    }

    @Test
    void latestIsScopedToFilteredRowsBeforeGrouping() {
        var f = new QueryFixture();
        var raw = new JdbcTemplate(f.dataSource);
        raw.update("DELETE FROM fct_inventory_di");
        raw.update(
                "INSERT INTO fct_inventory_di VALUES"
                    + " ('2024-02-08','SH','食品',1),('2024-02-09','SH','食品',7),('2024-02-09','BJ','食品',5),('2026-12-10','SH','数码',8),('2026-12-14','GD','食品',100),('2027-01-01','SH','食品',1000),('2026-12-11','SH','食品',NULL)");
        var user = DemoModel.supplyAnalyst("east", "华东", "华北");
        var q =
                Q.of(
                        "{'metrics':['stock_qty'],'dimensions':['area'],'filters':{'field':'category','op':'eq','value':'食品'},'options':{'rollup':'total'}}");
        assertThat(f.service.compile(q, user).resolvedTime()).isNull();
        var answer = f.service.answer(q, user);
        var r = answer.result();
        assertThat(r.lineage().resolvedTime().start()).hasToString("2024-02-09");
        assertThat(r.lineage().resolvedTime().end()).hasToString("2024-02-09");
        assertThat(answer.effective().time().range().start()).hasToString("2024-02-09");
        assertThat(r.rows())
                .hasSize(2)
                .allSatisfy(row -> assertThat(row).containsOnlyKeys("stock_qty", "area"));
        assertThat(r.total()).containsEntry("stock_qty", 12.0);
        assertThat(f.service.execute(q, ROOT).total()).containsEntry("stock_qty", 100.0);
        assertThat(f.service.execute(q, user).lineage().resolvedTime())
                .isEqualTo(r.lineage().resolvedTime());
        raw.update("INSERT INTO fct_inventory_di VALUES ('2026-12-12','SH','食品',25)");
        var advanced = f.service.execute(q, user);
        assertThat(advanced.lineage().resolvedTime().start()).hasToString("2026-12-12");
        assertThat(advanced.total()).containsEntry("stock_qty", 25.0);
        assertThat(f.service.execute(answer.effective(), user).total())
                .containsEntry("stock_qty", 12.0);
        var empty =
                f.service.execute(
                        Q.of(
                                "{'metrics':['stock_qty'],'filters':{'field':'category','op':'eq','value':'服饰'}}"),
                        user);
        assertThat(empty.rows()).isEmpty();
        assertThat(empty.lineage().resolvedTime()).isNull();
    }
}
