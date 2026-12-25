package io.staffos.analysis;

import static io.staffos.analysis.AnalysisFixture.gmvBy;
import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.analysis.AnalysisLayout.LayoutCondition;
import io.staffos.analysis.AnalysisLayout.LayoutFilter;
import io.staffos.analysis.AnalysisLayout.LayoutSort;
import io.staffos.analysis.AnalysisLayout.LayoutTime;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.Derived;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.SemanticQuery.OrderBy;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.util.List;
import org.junit.jupiter.api.Test;

class LayoutQueriesTest {

    @Test
    void aLayoutBecomesTheSemanticQueryItStandsFor() {
        AnalysisLayout l =
                new AnalysisLayout(
                        "ds_trade",
                        List.of("gmv", "order_cnt"),
                        List.of("area"),
                        "channel",
                        new LayoutTime("week", TimeRange.relative("last_n_weeks", 8), null),
                        List.of(
                                new LayoutFilter("channel", "in", List.of("直播", "搜索")),
                                new LayoutFilter("province", "like", List.of("江"))),
                        List.of(
                                new LayoutCondition("gmv", "gt", List.of(1000.0)),
                                new LayoutCondition("order_cnt", "between", List.of(1.0, 99.0))),
                        new LayoutSort("gmv", true),
                        50,
                        true,
                        "pivot",
                        java.util.List.of());

        SemanticQuery q = LayoutQueries.toQuery(l);

        assertThat(q.dataset()).as("the dataset only narrows the panel").isNull();
        assertThat(q.metrics()).extracting(MetricRef::metric).containsExactly("gmv", "order_cnt");
        assertThat(q.dimensions())
                .extracting(DimensionRef::dimension)
                .containsExactly("area", "channel");
        FilterNode where = q.filters();
        assertThat(where).isNotNull();
        assertThat(where.leaves())
                .extracting(FilterNode::field, FilterNode::op, FilterNode::value)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("channel", "in", List.of("直播", "搜索")),
                        org.assertj.core.groups.Tuple.tuple("province", "like", "%江%"));
        FilterNode having = q.having();
        assertThat(having).isNotNull();
        assertThat(having.leaves())
                .extracting(FilterNode::value)
                .containsExactly(1000.0, List.of(1.0, 99.0));
        TimeSpec time = q.time();
        assertThat(time).isNotNull();
        assertThat(time.grain()).isEqualTo("week");
        assertThat(time.compare()).isEmpty();
        assertThat(q.orderBy()).containsExactly(new OrderBy("gmv", true));
        assertThat(q.limit()).isEqualTo(50);
        assertThat(q.effectiveOptions().rollup()).isEqualTo("total");
    }

    @Test
    void defaultOrderIsByTimeWhenSplitByTimeOtherwiseByTheFirstMetric() {
        AnalysisLayout byWeek =
                new AnalysisLayout(
                        null,
                        List.of("gmv"),
                        List.of(),
                        null,
                        new LayoutTime("week", null, null),
                        List.of(),
                        List.of(),
                        null,
                        0,
                        false,
                        null,
                        java.util.List.of());
        assertThat(LayoutQueries.toQuery(byWeek).orderBy())
                .containsExactly(new OrderBy(AnalysisLayout.PERIOD, false));
        assertThat(byWeek.limit()).isEqualTo(AnalysisLayout.DEFAULT_LIMIT);
        assertThat(byWeek.chart()).isEqualTo("auto");

        assertThat(LayoutQueries.toQuery(gmvBy("area")).orderBy())
                .containsExactly(new OrderBy("gmv", true));
        assertThat(LayoutQueries.toQuery(gmvBy()).orderBy()).isEmpty();
    }

    @Test
    void anAnswersQueryOpensAsALayoutWithWhatCouldNotBeShown() {
        SemanticQuery q =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        "ds_trade",
                        List.of(MetricRef.of("gmv")),
                        List.of(new Derived("ratio", "gmv / 2")),
                        List.of(
                                DimensionRef.of("area"),
                                DimensionRef.of("province"),
                                DimensionRef.of("channel"),
                                DimensionRef.of("category"),
                                DimensionRef.of("extra")),
                        FilterNode.and(
                                List.of(
                                        FilterNode.leaf("area", "eq", "华东"),
                                        FilterNode.leaf("channel", "ne", "直播"),
                                        FilterNode.leaf("province", "like", "%江%"),
                                        FilterNode.leaf("area", "is_null", true),
                                        new FilterNode(
                                                null,
                                                List.of(FilterNode.leaf("area", "eq", "华南")),
                                                null,
                                                null,
                                                null))),
                        FilterNode.and(
                                List.of(
                                        FilterNode.leaf("gmv", "gte", 10),
                                        FilterNode.leaf("gmv", "gt", "abc"),
                                        FilterNode.leaf("order_cnt", "gt", 1))),
                        new TimeSpec(
                                "dt",
                                "week",
                                TimeRange.relative("last_week", null),
                                List.of("yoy"),
                                null,
                                null),
                        List.of(new OrderBy("gmv", true)),
                        30,
                        new SemanticQuery.Options("total", null, "prefer", null));

        LayoutQueries.FromQuery out = LayoutQueries.fromQuery(q);
        AnalysisLayout l = out.layout();

        assertThat(l.dataset()).isEqualTo("ds_trade");
        assertThat(l.rows()).containsExactly("area", "province", "channel");
        assertThat(l.column()).isEqualTo("category");
        assertThat(l.filters())
                .containsExactly(
                        new LayoutFilter("area", "in", List.of("华东")),
                        new LayoutFilter("channel", "not_in", List.of("直播")),
                        new LayoutFilter("province", "like", List.of("江")));
        assertThat(l.conditions())
                .containsExactly(new LayoutCondition("gmv", "gte", List.of(10.0)));
        assertThat(l.time().compare()).isEqualTo("yoy");
        assertThat(l.time().grain()).as("comparison wins over the grain").isNull();
        assertThat(l.sort()).isEqualTo(new LayoutSort("gmv", true));
        assertThat(l.limit()).isEqualTo(50);
        assertThat(l.total()).isTrue();
        assertThat(out.dropped())
                .hasSize(6)
                .anyMatch(d -> d.contains("维度"))
                .anyMatch(d -> d.contains("派生计算"))
                .anyMatch(d -> d.contains("「或」"))
                .anyMatch(d -> d.contains("is_null"))
                .anyMatch(d -> d.contains("abc") || d.contains("gmv gt"))
                .anyMatch(d -> d.contains("order_cnt"));
    }

    @Test
    void droppedCalculationsAreNamedInPlainWords() {
        SemanticQuery q =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        "ds_trade",
                        List.of(MetricRef.of("gmv")),
                        List.of(
                                new Derived("gmv_share", "share(gmv)"),
                                new Derived("gmv_daily", "daily(gmv)"),
                                new Derived("gmv_gap", "vs_average(gmv)"),
                                new Derived("gmv_rank", "rank_top(gmv)")),
                        List.of(DimensionRef.of("area")),
                        null,
                        FilterNode.and(
                                List.of(
                                        FilterNode.leaf("gmv_share", "gt", 0.2),
                                        FilterNode.leaf("gmv_wow", "lt", -0.1))),
                        new TimeSpec(
                                "dt",
                                null,
                                TimeRange.relative("last_week", null),
                                List.of("wow"),
                                null,
                                null),
                        List.of(),
                        null,
                        null);
        assertThat(LayoutQueries.fromQuery(q).dropped())
                .containsExactly("派生计算（占比、日均值、与平均值比较、排名百分比）", "占比条件", "环比条件");
    }

    @Test
    void aRatioIsLeftOutTogetherWithItsOrder() {
        SemanticQuery q =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(MetricRef.of("refund_amount"), MetricRef.of("gmv")),
                        List.of(new Derived("metric_ratio", "ratio(refund_amount, gmv)")),
                        List.of(DimensionRef.of("area")),
                        null,
                        FilterNode.leaf("metric_ratio", "gt", 0.05),
                        null,
                        List.of(new SemanticQuery.OrderBy("metric_ratio", true)),
                        5,
                        null);
        var opened = LayoutQueries.fromQuery(q);
        assertThat(opened.dropped()).containsExactly("派生计算（两个指标的比例）", "两个指标的比例条件");
        assertThat(opened.layout().sort()).isNull();
        assertThat(opened.layout().metrics()).containsExactly("refund_amount", "gmv");
    }

    @Test
    void aKindOfDayAndAHolidayComparisonAreNamedWhenLeftOut() {
        TimeSpec.Span before =
                new TimeSpec.Span(
                        java.time.LocalDate.of(2025, 10, 1), java.time.LocalDate.of(2025, 10, 8));
        TimeRange holiday =
                new TimeRange(
                        null,
                        null,
                        java.time.LocalDate.of(2026, 10, 1),
                        java.time.LocalDate.of(2026, 10, 7),
                        before);
        var opened =
                LayoutQueries.fromQuery(
                        new SemanticQuery(
                                SemanticQuery.VERSION,
                                null,
                                List.of(MetricRef.of("gmv")),
                                List.of(),
                                List.of(),
                                null,
                                null,
                                new TimeSpec(
                                        null,
                                        null,
                                        holiday,
                                        List.of("yoy"),
                                        null,
                                        null,
                                        TimeSpec.WORKDAY),
                                List.of(),
                                null,
                                null));
        assertThat(opened.dropped()).containsExactly("只看工作日", "与去年同一节日的对比");
        assertThat(opened.layout().time().compare()).isNull();
        assertThat(opened.layout().time().range().lastYear()).isNull();
    }

    @Test
    void aRoundTripKeepsTheLayout() {
        // A query does not say which dimension was the column; saved analyses keep the layout
        // itself.
        AnalysisLayout l =
                new AnalysisLayout(
                        null,
                        List.of("gmv"),
                        List.of("area", "channel"),
                        null,
                        new LayoutTime("month", TimeRange.relative("last_n_months", 3), null),
                        List.of(new LayoutFilter("channel", "not_in", List.of("直播"))),
                        List.of(new LayoutCondition("gmv", "lt", List.of(5.0))),
                        new LayoutSort("area", false),
                        500,
                        false,
                        "auto",
                        java.util.List.of());
        assertThat(LayoutQueries.fromQuery(LayoutQueries.toQuery(l)).layout()).isEqualTo(l);
    }

    @Test
    void rowLimitsSnapToTheOfferedSizes() {
        assertThat(LayoutQueries.limitFor(null)).isEqualTo(100);
        assertThat(LayoutQueries.limitFor(7)).isEqualTo(10);
        assertThat(LayoutQueries.limitFor(100)).isEqualTo(100);
        assertThat(LayoutQueries.limitFor(5000)).isEqualTo(1000);
    }

    @Test
    void dimensionsListRowsThenTheColumn() {
        AnalysisLayout l = gmvBy("area");
        assertThat(l.dimensions()).containsExactly("area");
        AnalysisLayout withColumn =
                new AnalysisLayout(
                        null,
                        l.metrics(),
                        l.rows(),
                        "channel",
                        l.time(),
                        List.of(),
                        List.of(),
                        null,
                        10,
                        false,
                        "auto",
                        java.util.List.of());
        assertThat(withColumn.dimensions()).containsExactly("area", "channel");
    }
}
