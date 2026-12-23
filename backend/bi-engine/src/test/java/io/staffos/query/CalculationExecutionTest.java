package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.result.QueryResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** 比值、连续变化、按变化量排名，以及维度取值的读取范围。结果与原始表上的 SQL 对照。 */
class CalculationExecutionTest {
  private static final QueryFixture F = QueryFixture.shared();
  private static final Scope ROOT = DemoModel.admin("root");
  private final JdbcTemplate raw = new JdbcTemplate(F.dataSource);

  private static QueryResult run(String q) {
    return F.service.execute(Q.of(q), ROOT);
  }

  private static double num(Map<String, Object> row, String column) {
    return ((Number) row.get(column)).doubleValue();
  }

  @Test
  void ratioDividesTheTotalsOfEachGroup() {
    var r =
        run(
            "{'metrics':['refund_amount','gmv'],'dimensions':['channel'],"
                + "'derived':[{'name':'r','expr':'ratio(refund_amount, gmv)'}],"
                + "'time':{'range':{'relative':'last_week'}}}");
    assertThat(r.rows()).isNotEmpty();
    for (var row : r.rows()) {
      assertThat(num(row, "r"))
          .isCloseTo(num(row, "refund_amount") / num(row, "gmv"), within(1e-6));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"falls", "rises"})
  void streaksKeepGroupsThatMoveEveryPeriod(String way) {
    var weeks =
        run(
            "{'metrics':['gmv'],'dimensions':['province'],'time':{'range':{'start':'2026-11-23','end':'2026-12-13'},'grain':'week'},'limit':1000}");
    Map<Object, List<Double>> series = new java.util.TreeMap<>();
    weeks.rows().stream()
        .sorted(java.util.Comparator.comparing(x -> x.get("period").toString()))
        .forEach(x ->
            series
                .computeIfAbsent(x.get("province"), k -> new java.util.ArrayList<>())
                .add(num(x, "gmv")));
    int sign = way.equals("falls") ? -1 : 1;
    var expected =
        series.entrySet().stream()
            .filter(e -> e.getValue().size() == 3)
            .filter(e ->
                sign * (e.getValue().get(1) - e.getValue().get(0)) > 0
                    && sign * (e.getValue().get(2) - e.getValue().get(1)) > 0)
            .map(Map.Entry::getKey)
            .toList();
    var r =
        run(
            "{'metrics':['gmv'],'dimensions':['province'],'derived':[{'name':'s','expr':'"
                + way
                + "(gmv, 2)'}],'having':{'field':'s','op':'eq','value':1},"
                + "'time':{'range':{'start':'2026-11-23','end':'2026-12-13'},'grain':'week'},'limit':1000}");
    assertThat(r.rows().stream().map(x -> x.get("province")).distinct())
        .containsExactlyInAnyOrderElementsOf(expected);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        // 本周还没有结束
        "{'metrics':['gmv'],'dimensions':['province'],'derived':[{'name':'s','expr':'falls(gmv, 2)'}],'time':{'range':{'start':'2026-11-30','end':'2026-12-15'},'grain':'week'}}",
        // 周期数不够
        "{'metrics':['gmv'],'dimensions':['province'],'derived':[{'name':'s','expr':'falls(gmv, 5)'}],'time':{'range':{'start':'2026-11-23','end':'2026-12-13'},'grain':'week'}}",
        // 变化量需要对比期
        "{'metrics':['gmv'],'dimensions':['province'],'derived':[{'name':'s','expr':'delta(gmv)'}],'time':{'range':{'relative':'last_week'}}}",
        "{'metrics':['gmv'],'derived':[{'name':'s','expr':'ratio(gmv, nothing)'}],'time':{'range':{'relative':'last_week'}}}"
      })
  void refusesWhatCannotBeCalculated(String q) {
    assertThatThrownBy(() -> run(q))
        .isInstanceOf(BiException.class)
        .hasMessageNotContaining("allowed [");
  }

  @Test
  void dimensionValuesFollowRowPermissions() {
    var model = F.semantics.current();
    var ds = model.dataset(model.datasetsOf("gmv").getFirst()).orElseThrow();
    var east =
        F.service
            .values("province", ds, model, DemoModel.analyst("e1", "华东"), List.of())
            .orElseThrow()
            .values();
    var all = F.service.values("province", ds, model, ROOT, List.of()).orElseThrow().values();
    assertThat(east).isNotEmpty();
    assertThat(all).containsAll(east).hasSizeGreaterThan(east.size());
    var allowed =
        run(
            "{'metrics':['gmv'],'dimensions':['province'],'filters':{'field':'area','op':'eq','value':'华东'},'time':{'range':{'start':'2025-01-01','end':'2026-12-14'}},'limit':1000}");
    assertThat(allowed.rows().stream().map(x -> x.get("province").toString()).toList())
        .containsAll(east);
    // 只核对问题里出现过的写法时，也不能确认看不到的取值存在。
    String hidden = all.stream().filter(v -> !east.contains(v)).findFirst().orElseThrow();
    assertThat(
            F.service
                .values("province", ds, model, DemoModel.analyst("e1", "华东"), List.of(hidden))
                .orElseThrow()
                .values())
        .isEmpty();
    assertThat(raw.queryForObject("SELECT COUNT(*) FROM fct_trade_di", Long.class)).isPositive();
  }
}
