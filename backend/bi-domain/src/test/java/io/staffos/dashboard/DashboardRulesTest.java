package io.staffos.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.dashboard.DashboardSpec.DimensionFilter;
import io.staffos.dashboard.DashboardSpec.Filters;
import io.staffos.dashboard.DashboardSpec.Layout;
import io.staffos.dashboard.DashboardSpec.TimeFilter;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DashboardRulesTest {
    final DashboardFixture fx = new DashboardFixture();
    final SemanticModel model = fx.semantics.current();

    private DashboardSpec spec(Widget... widgets) {
        return new DashboardSpec("看板", "", Filters.NONE, List.of(widgets));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "kpi|{'metrics':['gmv'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}}}|指标卡需要"
                    + " 1 个指标",
                "line|{'metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}|折线图需要按日、周、月或季度",
                "bar|{'metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}|柱状图需要",
                "table|{'metrics':['gmv'],'dimensions':['area','channel','province','category'],'time':{'range':{'relative':'last_week'}}}|表格需要",
                "kpi|{'metrics':['gmv']}|请选择时间范围",
                "kpi|{'metrics':['gmv'],'time':{'range':{'relative':'last_week'},'compare':['wow','yoy']}}|最多"
                    + " 1 种对比",
                "table|{'metrics':['gmv'],'time':{'range':{'relative':'last_week'},'grain':'year'}}|粒度只能是",
                "kpi|{'metrics':['gmv'],'time':{'range':{'relative':'last_n_days','n':400}}}|N 为"
                        + " 1–366",
            })
    void widgetShapes(String kind, String json, String message) {
        Widget w = fx.widget("w1", kind, json);
        assertThatThrownBy(() -> DashboardRules.validate(spec(w), model))
                .hasMessageContaining(message);
    }

    @Test
    void automaticPeriodDoesNotFollowANewGlobalFilter() {
        var original = fx.widget("w1", "kpi", "{'metrics':['gmv'],'time':{}}");
        DashboardRules.validate(spec(original), model);
        assertThat(DashboardRules.normalize(original, model).followTime()).isFalse();
        var explicit =
                fx.widget(
                        "w1",
                        "kpi",
                        "{'metrics':['gmv'],'time':{'range':{'relative':'last_month'}}}");
        assertThatCode(() -> DashboardRules.protectExisting(original, explicit))
                .doesNotThrowAnyException();
    }

    @Test
    void dashboardLimits() {
        Widget kpi =
                fx.widget(
                        "w1",
                        "kpi",
                        "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}");
        assertThatThrownBy(() ->
                        DashboardRules.validate(
                                new DashboardSpec(" ", "", Filters.NONE, List.of()), model))
                .hasMessageContaining("看板名称");
        assertThatThrownBy(() -> DashboardRules.validate(spec(kpi, kpi), model))
                .hasMessageContaining("重复");
        List<Widget> many = new ArrayList<>();
        for (int i = 0; i <= DashboardRules.MAX_WIDGETS; i++) {
            many.add(kpi.withId("w" + i));
        }
        assertThatThrownBy(() ->
                        DashboardRules.validate(
                                new DashboardSpec("看板", "", Filters.NONE, many), model))
                .hasMessageContaining("最多 30 个组件");
        Widget wide =
                new Widget("w1", "kpi", "", kpi.query(), null, new Layout(5, "S"), true, true);
        assertThatThrownBy(() -> DashboardRules.validate(spec(wide), model))
                .hasMessageContaining("尺寸");
        Widget blank = DashboardFixture.text("t1", " ");
        assertThatThrownBy(() -> DashboardRules.validate(spec(blank), model))
                .hasMessageContaining("文本组件");
        Widget unknown = new Widget("w1", "pie", "", kpi.query(), null, null, true, true);
        assertThatThrownBy(() -> DashboardRules.validate(spec(unknown), model))
                .hasMessageContaining("不支持");
    }

    @Test
    void filterLimits() {
        List<DimensionFilter> six = new ArrayList<>();
        for (String d : List.of("area", "province", "channel", "category", "area", "channel")) {
            six.add(new DimensionFilter(d, List.of()));
        }
        assertThatThrownBy(() ->
                        DashboardRules.validate(
                                new DashboardSpec("看板", "", new Filters(null, six), List.of()),
                                model))
                .hasMessageContaining("最多 5 个");
        Filters dup =
                new Filters(
                        null,
                        List.of(
                                new DimensionFilter("area", List.of()),
                                new DimensionFilter("area", List.of())));
        assertThatThrownBy(() ->
                        DashboardRules.validate(new DashboardSpec("看板", "", dup, List.of()), model))
                .hasMessageContaining("重复");
        Filters missing = new Filters(null, List.of(new DimensionFilter("nope", List.of())));
        assertThatThrownBy(() ->
                        DashboardRules.validate(
                                new DashboardSpec("看板", "", missing, List.of()), model))
                .hasMessageContaining("维度不存在");
        Filters badTime =
                new Filters(new TimeFilter(new TimeRange("someday", null, null, null)), List.of());
        assertThatThrownBy(() ->
                        DashboardRules.validate(
                                new DashboardSpec("看板", "", badTime, List.of()), model))
                .hasMessageContaining("不支持的时间范围");
    }

    @Test
    void aCardCanCompareWithThePreviousPeriod() {
        Widget card =
                fx.widget(
                        "w1",
                        "kpi",
                        "{'metrics':['gmv'],'time':{'range':{'relative':'last_n_days','n':30},'compare':['pop']}}");
        var spec = new DashboardSpec("看板", "", null, List.of(card));
        assertThatCode(() -> DashboardRules.validate(spec, model)).doesNotThrowAnyException();
        assertThat(io.staffos.monitor.Condition.compareLabel("pop")).isEqualTo("环比上期");
    }

    @Test
    void normalizeCapsRowsAndGeneratesTitles() {
        Widget bar =
                DashboardRules.normalize(
                        fx.widget(
                                "w1",
                                "bar",
                                "{'metrics':['gmv','order_cnt'],'dimensions':['channel'],'time':{'range':{'relative':'last_n_weeks','n':8}}}"),
                        model);
        assertThat(bar.query().limit()).isEqualTo(DashboardRules.BAR_DEFAULT_ROWS);
        assertThat(bar.title()).isEqualTo("近8周各渠道GMV、订单数");
        Widget table =
                DashboardRules.normalize(
                        fx.widget(
                                "w1",
                                "table",
                                "{'metrics':['gmv'],'time':{'range':{'relative':'this_month'}},'limit':5000}"),
                        model);
        assertThat(table.query().limit()).isEqualTo(DashboardRules.TABLE_ROWS);
        assertThat(
                        DashboardRules.title(
                                fx.query(
                                        "{'metrics':['gmv','order_cnt'],'derived':[{'name':'a','expr':'share(gmv)'},"
                                            + "{'name':'b','expr':'daily(order_cnt)'}],'dimensions':['channel'],"
                                            + "'time':{'range':{'relative':'last_week'}}}"),
                                model))
                .isEqualTo("上周各渠道GMV占比、日均订单数");
        assertThat(
                        DashboardRules.title(
                                fx.query(
                                        "{'metrics':['gmv','order_cnt'],'derived':[{'name':'metric_ratio','expr':'ratio(gmv,"
                                            + " order_cnt)'}],'dimensions':['channel'],"
                                            + "'time':{'range':{'relative':'last_week'}}}"),
                                model))
                .isEqualTo("上周各渠道GMV/订单数");
        Widget titled = new Widget("w1", "kpi", " 本周GMV ", table.query(), null, null, true, true);
        assertThat(DashboardRules.normalize(titled, model).title()).isEqualTo("本周GMV");
    }

    @ParameterizedTest
    @CsvSource({
        "today,,今天",
        "yesterday,,昨天",
        "this_week,,本周",
        "last_week,,上周",
        "last_n_days,7,近7天",
        "this_month,,本月",
        "last_month,,上月",
        "last_n_months,3,近3个月",
        "this_quarter,,本季度",
        "last_quarter,,上季度",
        "ytd,,今年",
        "last_year,,去年"
    })
    void timePhrases(String relative, Integer n, String phrase) {
        assertThat(DashboardRules.timePhrase(new TimeRange(relative, n, null, null)))
                .isEqualTo(phrase);
    }

    @Test
    void customRangePhrase() {
        assertThat(
                        DashboardRules.timePhrase(
                                new TimeRange(
                                        null,
                                        null,
                                        LocalDate.of(2026, 12, 1),
                                        LocalDate.of(2026, 12, 7))))
                .isEqualTo("2026-12-01至2026-12-07");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "{'metrics':['gmv'],'time':{'range':{'relative':'last_n_weeks','n':8},'grain':'week'}}|line",
                "{'metrics':['gmv'],'dimensions':['channel'],'time':{'range':{'relative':'last_week'}}}|bar",
                "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}|kpi",
                "{'metrics':['gmv','order_cnt'],'time':{'range':{'relative':'last_week'}}}|table",
                "{'metrics':['gmv'],'dimensions':['area','channel','province'],'time':{'range':{'relative':'last_week'}}}|table",
            })
    void kindFollowsTheQuery(String json, String kind) {
        assertThat(DashboardRules.kindFor(fx.query(json))).isEqualTo(kind);
    }
}
