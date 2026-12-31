package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Scope;
import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.result.QueryResult;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.NonAdditiveSpec;
import io.staffos.semantic.model.NonAdditiveSpec.WindowChoice;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** 在 H2 上执行半累加窗口查询，结果与手工算出的库存数核对。 */
class NonAdditiveExecutionTest {
    private static final Scope ROOT = DemoModel.admin("root");
    private static final String LAST_WEEK = "'time':{'range':{'relative':'last_week'}}";
    private static final QueryFixture F = fixture();

    /**
     * closing、opening 按品类分别取最新、最早快照，by_query 按查询维度取最新快照，east_closing 的口径只含华东。
     */
    private static QueryFixture fixture() {
        QueryFixture f =
                new QueryFixture(
                        DatasetPolicies.NONE,
                        model -> {
                            SemanticModel.Builder b = model.toBuilder();
                            var category = List.of("category");
                            add(b, model, "closing", WindowChoice.MAX, category, List.of());
                            add(b, model, "opening", WindowChoice.MIN, category, List.of());
                            add(b, model, "by_query", WindowChoice.MAX, List.of(), List.of());
                            add(
                                    b,
                                    model,
                                    "east_closing",
                                    WindowChoice.MAX,
                                    category,
                                    List.of(new FieldFilter("area", "eq", List.of("华东"))));
                            return b.build();
                        });
        JdbcTemplate jdbc = new JdbcTemplate(f.dataSource);
        jdbc.execute("DELETE FROM fct_inventory_di");
        // SH、ZJ 属于华东，GD 属于华南。服饰最新一天有三行并列，三个品类的最新日期各不相同。
        jdbc.batchUpdate(
                "INSERT INTO fct_inventory_di (dt, region_code, category, stock_qty) VALUES (?, ?,"
                        + " ?, ?)",
                List.of(
                        row("2026-11-28", "SH", "服饰", 10),
                        row("2026-11-30", "SH", "服饰", 20),
                        row("2026-11-30", "GD", "服饰", 5),
                        row("2026-11-29", "SH", "数码", 7),
                        row("2026-12-07", "SH", "服饰", 100),
                        row("2026-12-10", "SH", "服饰", 40),
                        row("2026-12-10", "ZJ", "服饰", 30),
                        row("2026-12-10", "GD", "服饰", 3),
                        row("2026-12-08", "SH", "数码", 50),
                        row("2026-12-09", "GD", "数码", 60),
                        row("2026-12-11", "SH", "食品", 9)));
        return f;
    }

    private static Object[] row(String day, String region, String category, int qty) {
        return new Object[] {LocalDate.parse(day), region, category, qty};
    }

    private static void add(
            SemanticModel.Builder b,
            SemanticModel model,
            String key,
            WindowChoice choice,
            List<String> groupings,
            List<FieldFilter> filters) {
        Metric stock = model.metric("stock_qty").orElseThrow();
        MetricCaliber c = model.caliber("stock_qty@v1").orElseThrow();
        b.putMetric(
                new Metric(
                        key,
                        key,
                        List.of(),
                        key,
                        stock.domain(),
                        stock.type(),
                        stock.unit(),
                        stock.format(),
                        stock.polarity(),
                        key + "@v1",
                        "admin",
                        List.of(),
                        false));
        b.putCaliber(
                new MetricCaliber(
                        key + "@v1",
                        key,
                        1,
                        c.dataset(),
                        c.aggregation(),
                        null,
                        null,
                        filters,
                        c.timeField(),
                        Additivity.SEMI_ADDITIVE,
                        key,
                        null,
                        null,
                        c.status(),
                        "admin",
                        null,
                        null,
                        new NonAdditiveSpec("dt", choice, groupings),
                        null));
    }

    private static QueryResult run(String query, Scope scope) {
        return F.service.execute(Q.of(query), scope);
    }

    private static double one(String query, Scope scope, String column) {
        QueryResult r = run(query, scope);
        assertThat(r.rows()).hasSize(1);
        return num(r.rows().getFirst(), column);
    }

    private static double num(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).doubleValue();
    }

    private static Map<String, Double> by(QueryResult r, String key, String value) {
        Map<String, Double> out = new LinkedHashMap<>();
        r.rows().forEach(x -> out.put(String.valueOf(x.get(key)), num(x, value)));
        return out;
    }

    /** 服饰 40+30+3，数码 60，食品 9。各品类取各自的最新日期，同一天的多行全部计入。 */
    @Test
    void eachGroupKeepsEveryRowOfItsOwnLatestSnapshot() {
        assertThat(one("{'metrics':['closing']," + LAST_WEEK + "}", ROOT, "closing"))
                .isEqualTo(142);
        assertThat(
                        by(
                                run(
                                        "{'metrics':['closing'],'dimensions':['category'],"
                                                + LAST_WEEK
                                                + "}",
                                        ROOT),
                                "category",
                                "closing"))
                .containsExactlyInAnyOrderEntriesOf(Map.of("服饰", 73d, "数码", 60d, "食品", 9d));
    }

    /** 期初为服饰 100、数码 50、食品 9。同一查询中的期初和期末互不影响。 */
    @Test
    void openingAndClosingAreRankedSeparately() {
        var r = run("{'metrics':['closing','opening']," + LAST_WEEK + "}", ROOT).rows();
        assertThat(r).hasSize(1);
        assertThat(num(r.getFirst(), "closing")).isEqualTo(142);
        assertThat(num(r.getFirst(), "opening")).isEqualTo(159);
    }

    /** 未配置分组时按查询维度取快照：不拆分时只剩全局最新一天，按品类拆分时各取各的最新一天。 */
    @Test
    void withoutGroupingsTheQueryDimensionsDecideThePartition() {
        assertThat(one("{'metrics':['by_query']," + LAST_WEEK + "}", ROOT, "by_query"))
                .isEqualTo(9);
        assertThat(
                        by(
                                run(
                                        "{'metrics':['by_query'],'dimensions':['category'],"
                                                + LAST_WEEK
                                                + "}",
                                        ROOT),
                                "category",
                                "by_query"))
                .containsExactlyInAnyOrderEntriesOf(Map.of("服饰", 73d, "数码", 60d, "食品", 9d));
    }

    /** 11 月为服饰 20+5、数码 7。合计行取整个区间的期末，不是两个月相加。 */
    @Test
    void monthsKeepTheirOwnClosingAndTheTotalIsTheLastOne() {
        var r =
                run(
                        "{'metrics':['closing'],'time':{'range':{'start':'2026-11-01','end':'2026-12-13'},"
                            + "'grain':'month'},'options':{'rollup':'total'}}",
                        ROOT);
        assertThat(by(r, "period", "closing").values()).containsExactly(32d, 142d);
        assertThat(num(java.util.Objects.requireNonNull(r.total()), "closing")).isEqualTo(142);
    }

    /** 先按品类取快照，再按大区汇总：数码最新一天只有华南，不会为华东补上更早的 50。 */
    @Test
    void joinedDimensionsSplitTheChosenSnapshot() {
        var r =
                run(
                        "{'metrics':['closing'],'dimensions':['area'],"
                                + LAST_WEEK
                                + ",'options':{'rollup':'total'}}",
                        ROOT);
        assertThat(by(r, "area", "closing"))
                .containsExactlyInAnyOrderEntriesOf(Map.of("华东", 79d, "华南", 63d));
        assertThat(num(java.util.Objects.requireNonNull(r.total()), "closing")).isEqualTo(142);
    }

    /** 华东数码的可见最新快照是 12-08 的 50，不能被无权查看的华南 12-09 挤掉。 */
    @Test
    void rowPermissionsApplyBeforeTheSnapshotIsChosen() {
        String q = "{'metrics':['closing']," + LAST_WEEK + "}";
        assertThat(one(q, DemoModel.supplyAnalyst("e", "华东"), "closing")).isEqualTo(129);
        assertThat(one(q, DemoModel.supplyAnalyst("s", "华南"), "closing")).isEqualTo(63);
    }

    /** 查询筛选和口径自带的过滤条件都先于取快照，结果一致。 */
    @Test
    void filtersApplyBeforeTheSnapshotIsChosen() {
        String east =
                "{'metrics':['closing'],'filters':{'field':'area','op':'eq','value':'华东'},"
                        + LAST_WEEK
                        + "}";
        assertThat(one(east, ROOT, "closing")).isEqualTo(129);
        assertThat(one("{'metrics':['east_closing']," + LAST_WEEK + "}", ROOT, "east_closing"))
                .isEqualTo(129);
    }

    /** 没有时间范围时仍按品类各取最新快照，不能先截到全局最新一天。 */
    @Test
    void withoutATimeRangeEachGroupStillUsesItsOwnLatestDay() {
        assertThat(one("{'metrics':['closing']}", ROOT, "closing")).isEqualTo(142);
    }

    /** 上一周（11-30 至 12-06）只有服饰 20+5。 */
    @Test
    void comparisonRanksEachPeriodOnItsOwn() {
        var row =
                run(
                                "{'metrics':['closing'],'time':{'range':{'relative':'last_week'},'compare':'wow'}}",
                                ROOT)
                        .rows()
                        .getFirst();
        assertThat(num(row, "closing")).isEqualTo(142);
        assertThat(num(row, "closing_wow_prev")).isEqualTo(25);
    }
}
