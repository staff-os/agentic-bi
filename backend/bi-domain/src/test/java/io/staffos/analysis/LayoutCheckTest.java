package io.staffos.analysis;

import static io.staffos.analysis.AnalysisFixture.ADA;
import static io.staffos.analysis.AnalysisFixture.ALICE;
import static io.staffos.analysis.AnalysisFixture.SAM;
import static io.staffos.analysis.AnalysisFixture.gmvBy;
import static io.staffos.analysis.AnalysisFixture.lastWeek;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.analysis.AnalysisLayout.LayoutCondition;
import io.staffos.analysis.AnalysisLayout.LayoutFilter;
import io.staffos.analysis.AnalysisLayout.LayoutSort;
import io.staffos.analysis.AnalysisLayout.LayoutTime;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class LayoutCheckTest {
    private final SemanticModel model = DemoModel.load(AnalysisFixture.ANCHOR);

    private static AnalysisLayout layout(
            List<String> metrics,
            List<String> rows,
            @Nullable String column,
            LayoutTime time,
            List<LayoutFilter> filters,
            List<LayoutCondition> conditions,
            @Nullable LayoutSort sort,
            int limit,
            String chart) {
        return new AnalysisLayout(
                null,
                metrics,
                rows,
                column,
                time,
                filters,
                conditions,
                sort,
                limit,
                false,
                chart,
                java.util.List.of());
    }

    private void rejects(AnalysisLayout l, Scope s, String message) {
        assertThatThrownBy(() -> LayoutCheck.validate(l, model, s))
                .isInstanceOf(BiException.class)
                .hasMessageContaining(message);
    }

    @Test
    void aPlainLayoutPasses() {
        LayoutCheck.validate(gmvBy("area", "channel"), model, SAM);
    }

    @Test
    void metricsMustBePickedVisibleAndFew() {
        rejects(
                gmvBy().with(List.of(), List.of(), null, List.of(), List.of(), null),
                SAM,
                "至少选一个指标");
        rejects(
                gmvBy().with(
                                Collections.nCopies(11, "gmv"),
                                List.of(),
                                null,
                                List.of(),
                                List.of(),
                                null),
                SAM,
                "最多选 10 个指标");
        rejects(
                gmvBy().with(List.of("gmv", "gmv"), List.of(), null, List.of(), List.of(), null),
                SAM,
                "指标重复");
        rejects(
                gmvBy().with(List.of("stock_qty"), List.of(), null, List.of(), List.of(), null),
                ALICE,
                "没有权限");
        rejects(
                gmvBy().with(List.of("nope"), List.of(), null, List.of(), List.of(), null),
                SAM,
                "不存在");
    }

    @Test
    void dimensionsMustBeFewDistinctVisibleAndFitTheMetrics() {
        rejects(gmvBy("area", "province", "channel", "category"), ADA, "行维度最多 3 个");
        rejects(
                gmvBy("area")
                        .with(List.of("gmv"), List.of("area"), "area", List.of(), List.of(), null),
                SAM,
                "同一个维度不能放两次");
        rejects(gmvBy("category"), ALICE, "维度「category」不存在或你没有权限");
        rejects(gmvBy("category"), ADA, "「GMV」的数据集「交易渠道日汇总」没有「品类」");
        rejects(
                gmvBy().with(
                                List.of("stock_qty"),
                                List.of(),
                                null,
                                List.of(new LayoutFilter("channel", "in", List.of("直播"))),
                                List.of(),
                                null),
                ADA,
                "没有「渠道」");
        rejects(
                new AnalysisLayout(
                        "ds_inventory",
                        List.of("gmv"),
                        List.of(),
                        null,
                        lastWeek(),
                        List.of(),
                        List.of(),
                        null,
                        10,
                        false,
                        "auto",
                        java.util.List.of()),
                ALICE,
                "数据集「ds_inventory」不存在");
    }

    @Test
    void timeSettingsMustMakeSense() {
        AnalysisLayout base = gmvBy();
        rejects(withTime(base, new LayoutTime("hour", null, null)), SAM, "不支持的时间粒度");
        rejects(withTime(base, new LayoutTime(null, null, "qoq")), SAM, "不支持的对比方式");
        rejects(withTime(base, new LayoutTime("week", null, "yoy")), SAM, "二选一");
        rejects(
                withTime(
                        base,
                        new LayoutTime(
                                null,
                                TimeRange.absolute(
                                        LocalDate.of(2026, 2, 1), LocalDate.of(2026, 1, 1)),
                                null)),
                SAM,
                "结束日期不能早于开始日期");
        rejects(
                withTime(
                        base,
                        new LayoutTime(
                                null,
                                TimeRange.absolute(
                                        LocalDate.of(2020, 1, 1), LocalDate.of(2026, 1, 1)),
                                null)),
                SAM,
                "最长 3 年");
        rejects(
                withTime(base, new LayoutTime(null, new TimeRange(null, null, null, null), null)),
                SAM,
                "请填写开始和结束日期");
        LayoutCheck.validate(
                withTime(
                        base,
                        new LayoutTime(
                                null,
                                TimeRange.absolute(
                                        LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 1)),
                                "yoy")),
                model,
                SAM);
    }

    private static AnalysisLayout withTime(AnalysisLayout l, LayoutTime t) {
        return layout(
                l.metrics(),
                l.rows(),
                l.column(),
                t,
                l.filters(),
                l.conditions(),
                l.sort(),
                l.limit(),
                l.chart());
    }

    @Test
    void filtersAndConditionsAreChecked() {
        List<LayoutFilter> many = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            many.add(new LayoutFilter("area", "in", List.of("华东")));
        }
        rejects(
                gmvBy().with(List.of("gmv"), List.of(), null, many, List.of(), null),
                SAM,
                "最多 20 条");
        rejects(filter(new LayoutFilter("area", "eq", List.of("华东"))), SAM, "筛选方式不支持");
        rejects(filter(new LayoutFilter("area", "in", List.of())), SAM, "还没有选取值");
        rejects(filter(new LayoutFilter("area", "in", List.of(" "))), SAM, "还没有选取值");
        rejects(
                filter(new LayoutFilter("area", "in", Collections.nCopies(501, "华东"))),
                SAM,
                "最多 500 个");
        rejects(filter(new LayoutFilter("area", "like", List.of("华", "东"))), SAM, "只能填一个词");

        List<LayoutCondition> conds =
                Collections.nCopies(6, new LayoutCondition("gmv", "gt", List.of(1.0)));
        rejects(
                gmvBy().with(List.of("gmv"), List.of(), null, List.of(), conds, null),
                SAM,
                "最多 5 条");
        rejects(condition(new LayoutCondition("order_cnt", "gt", List.of(1.0))), SAM, "只能用已选的指标");
        rejects(condition(new LayoutCondition("gmv", "eq", List.of(1.0))), SAM, "不支持的指标条件");
        rejects(condition(new LayoutCondition("gmv", "between", List.of(1.0))), SAM, "需要 2 个数值");
    }

    private static AnalysisLayout filter(LayoutFilter f) {
        return gmvBy().with(List.of("gmv"), List.of(), null, List.of(f), List.of(), null);
    }

    private static AnalysisLayout condition(LayoutCondition c) {
        return gmvBy().with(List.of("gmv"), List.of(), null, List.of(), List.of(c), null);
    }

    @Test
    void sortLimitAndChartAreChecked() {
        AnalysisLayout l = gmvBy("area");
        rejects(
                l.with(
                        l.metrics(),
                        l.rows(),
                        null,
                        List.of(),
                        List.of(),
                        new LayoutSort("channel", true)),
                SAM,
                "排序只能按");
        rejects(
                l.with(
                        l.metrics(),
                        l.rows(),
                        null,
                        List.of(),
                        List.of(),
                        new LayoutSort("period", true)),
                SAM,
                "排序只能按");
        LayoutCheck.validate(
                l.with(
                        l.metrics(),
                        l.rows(),
                        null,
                        List.of(),
                        List.of(),
                        new LayoutSort("area", false)),
                model,
                SAM);
        rejects(
                layout(
                        l.metrics(),
                        l.rows(),
                        null,
                        l.time(),
                        List.of(),
                        List.of(),
                        null,
                        30,
                        "auto"),
                SAM,
                "前 N 条");
        rejects(
                layout(
                        l.metrics(),
                        l.rows(),
                        null,
                        l.time(),
                        List.of(),
                        List.of(),
                        null,
                        10,
                        "radar"),
                SAM,
                "不支持的图表类型");
        LayoutCheck.validate(
                layout(
                        l.metrics(),
                        List.of(),
                        null,
                        new LayoutTime("day", null, null),
                        List.of(),
                        List.of(),
                        new LayoutSort("period", true),
                        10,
                        "line"),
                model,
                SAM);
    }

    @Test
    void pruningRemovesWhatTheViewerCannotUseAndSaysSo() {
        AnalysisLayout saved =
                new AnalysisLayout(
                        null,
                        List.of("gmv", "stock_qty"),
                        List.of("area", "category"),
                        null,
                        lastWeek(),
                        List.of(
                                new LayoutFilter("category", "in", List.of("服饰")),
                                new LayoutFilter("area", "in", List.of("华东"))),
                        List.of(new LayoutCondition("stock_qty", "gt", List.of(1.0))),
                        new LayoutSort("stock_qty", true),
                        100,
                        false,
                        "auto",
                        java.util.List.of());

        LayoutQueries.FromQuery forAlice = LayoutCheck.prune(saved, model, ALICE);

        AnalysisLayout l = forAlice.layout();
        assertThat(l.metrics()).containsExactly("gmv");
        assertThat(l.rows()).containsExactly("area");
        assertThat(l.filters()).containsExactly(new LayoutFilter("area", "in", List.of("华东")));
        assertThat(l.conditions()).isEmpty();
        assertThat(l.sort()).isNull();
        assertThat(forAlice.dropped()).containsExactly("指标「stock_qty」", "维度「category」");

        LayoutQueries.FromQuery forAda = LayoutCheck.prune(saved, model, ADA);
        assertThat(forAda.layout().metrics()).containsExactly("gmv", "stock_qty");
        assertThat(forAda.dropped()).as("品类 does not fit GMV").containsExactly("维度「品类」");
    }
}
