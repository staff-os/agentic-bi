package io.staffos.dashboard;

import static io.staffos.dashboard.DashboardFixture.ADMIN;
import static io.staffos.dashboard.DashboardFixture.ALICE;
import static io.staffos.dashboard.DashboardFixture.BOB;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.staffos.analysis.AnalysisLayout.Calculation;
import io.staffos.dashboard.DashboardRecord.Visibility;
import io.staffos.dashboard.DashboardService.WidgetData;
import io.staffos.dashboard.DashboardSpec.DimensionFilter;
import io.staffos.dashboard.DashboardSpec.Filters;
import io.staffos.dashboard.DashboardSpec.TimeFilter;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 看板中的计算字段：按查看人权限、当前筛选和下钻重新计算，失效时说明原因。 */
class DashboardCalculationsTest {
    private static final String DETAIL =
            "{'metrics':['gmv'],'dimensions':['area','province','channel'],"
                    + "'time':{'range':{'relative':'last_week'}},"
                    + "'order_by':[{'field':'gmv','desc':true}],'limit':500}";
    private static final String BY_AREA =
            "{'metrics':['gmv'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}},"
                    + "'order_by':[{'field':'gmv','desc':true}],'limit':100}";

    final DashboardFixture fx = new DashboardFixture();
    final DashboardService service = fx.service;

    private static Calculation calc(String label, String op, String... by) {
        return new Calculation(label, "gmv", op, List.of(by), null);
    }

    private Widget table(String id, String query, Calculation... calculations) {
        Widget w = fx.widget(id, "table", query);
        return with(w, w.kind(), calculations);
    }

    private static Widget with(Widget w, String kind, Calculation... calculations) {
        return new Widget(
                w.id(),
                kind,
                id(w),
                w.query(),
                null,
                w.layout(),
                true,
                true,
                List.of(calculations));
    }

    private static String id(Widget w) {
        return "组件" + w.id();
    }

    private String published(Widget... widgets) {
        DashboardSpec spec =
                new DashboardSpec(
                        "占比看板",
                        "",
                        new Filters(
                                new TimeFilter(TimeRange.relative("last_week", null)),
                                List.of(new DimensionFilter("channel", List.of()))),
                        List.of(widgets));
        DashboardRecord r = service.create(ADMIN, "占比看板", null);
        r = service.save(ADMIN, r.id(), r.version(), spec);
        r = service.setVisibility(ADMIN, r.id(), Visibility.TENANT);
        return service.publish(ADMIN, r.id(), r.version()).id();
    }

    private static String column(WidgetData d, String label) {
        return d.result().columns().stream()
                .filter(c -> c.label().equals(label))
                .findFirst()
                .orElseThrow()
                .name();
    }

    private static double sum(WidgetData d, String column) {
        return d.result().rows().stream().mapToDouble(r -> number(r, column)).sum();
    }

    private static double number(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).doubleValue();
    }

    private static FilterState filter(String channel) {
        return new FilterState(null, Map.of("channel", List.of(channel)), Map.of(), false, false);
    }

    private static FilterState drill(String area) {
        return FilterState.NONE.withDrill(List.of(new DrillStep("area", area, null)));
    }

    @Test
    void everyViewerGetsSharesOfTheirOwnRows() {
        String id = published(table("w1", DETAIL, calc("占比", "share"), calc("排名", "rank")));

        WidgetData all = service.data(ADMIN, id, "w1", FilterState.NONE);
        // 默认预览只有 20 行，计算必须覆盖整页。
        assertThat(all.result().rows()).hasSizeGreaterThan(20).hasSize(all.result().rowCount());
        assertThat(sum(all, column(all, "占比"))).isCloseTo(1, within(1e-9));
        assertThat(all.notices()).isEmpty();

        WidgetData east = service.data(ALICE, id, "w1", FilterState.NONE);
        WidgetData south = service.data(BOB, id, "w1", FilterState.NONE);
        assertThat(east.result().rows()).allMatch(r -> r.get("area").equals("华东"));
        assertThat(south.result().rows()).allMatch(r -> r.get("area").equals("华南"));
        for (WidgetData d : List.of(east, south)) {
            assertThat(sum(d, column(d, "占比"))).isCloseTo(1, within(1e-9));
            assertThat(number(d.result().rows().getFirst(), column(d, "排名"))).isEqualTo(1);
        }
    }

    @Test
    void filtersLinkageAndRefreshRecalculate() {
        String id =
                published(
                        table("w1", DETAIL, calc("占比", "share"), calc("大区总额", "fixed", "area")),
                        fx.widget("w2", "bar", BY_AREA));
        WidgetData before = service.data(ADMIN, id, "w1", FilterState.NONE);
        WidgetData live = service.data(ADMIN, id, "w1", filter("直播"));
        assertThat(live.applied()).containsExactly("channel");
        assertThat(live.result().rows()).allMatch(r -> r.get("channel").equals("直播"));
        assertThat(sum(live, column(live, "占比"))).isCloseTo(1, within(1e-9));
        double east = areaGmv(live);
        assertThat(eastTotal(live)).isCloseTo(east, within(0.01)).isLessThan(eastTotal(before));

        // 刷新只跳过缓存，结果不变。
        FilterState refresh =
                new FilterState(null, Map.of("channel", List.of("直播")), Map.of(), true, false);
        assertThat(service.data(ADMIN, id, "w1", refresh).result().rows())
                .isEqualTo(live.result().rows());

        // 联动作用于不按该维度拆分的组件。
        String other =
                published(
                        table(
                                "w1",
                                "{'metrics':['gmv'],'dimensions':['channel'],'time':{'range':{'relative':'last_week'}},'limit':100}",
                                calc("占比", "share")),
                        fx.widget("w2", "bar", BY_AREA));
        FilterState linked =
                new FilterState(null, Map.of(), Map.of("area", List.of("华东")), false, false);
        WidgetData l = service.data(ADMIN, other, "w1", linked);
        assertThat(l.applied()).containsExactly("area");
        assertThat(sum(l, column(l, "占比"))).isCloseTo(1, within(1e-9));
    }

    private static double areaGmv(WidgetData d) {
        return d.result().rows().stream()
                .filter(r -> r.get("area").equals("华东"))
                .mapToDouble(r -> number(r, "gmv"))
                .sum();
    }

    private static double eastTotal(WidgetData d) {
        String column = column(d, "大区总额");
        return d.result().rows().stream()
                .filter(r -> r.get("area").equals("华东"))
                .mapToDouble(r -> number(r, column))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void drillingExplainsFieldsThatLostTheirGroupAndRecalculatesTheRest() throws IOException {
        String id =
                published(table("w1", BY_AREA, calc("占比", "share"), calc("大区总额", "fixed", "area")));
        WidgetData d = service.data(ADMIN, id, "w1", drill("华东"));
        assertThat(d.result().columns()).anyMatch(c -> c.name().equals("province"));
        assertThat(sum(d, column(d, "占比"))).isCloseTo(1, within(1e-9));
        assertThat(d.result().columns()).noneMatch(c -> c.label().equals("大区总额"));
        assertThat(d.notices()).containsExactly("下钻后不再按「大区」展示，计算字段「大区总额」暂不显示，返回上一层后恢复");
        assertThat(service.data(ADMIN, id, "w1", FilterState.NONE).notices()).isEmpty();

        var plain = service.export(ALICE, id, FilterState.NONE, Map.of());
        assertThat(String.join("", DashboardEnhancementsTest.unzip(plain.content()).values()))
                .contains("占比", "大区总额", "华东")
                .doesNotContain("华南", "暂不显示");
        var drilled =
                service.export(
                        ADMIN,
                        id,
                        FilterState.NONE,
                        Map.of("w1", List.of(new DrillStep("area", "华东", null))));
        assertThat(String.join("", DashboardEnhancementsTest.unzip(drilled.content()).values()))
                .contains("计算字段「大区总额」暂不显示");
    }

    @Test
    void allFieldsLostStillShowsTheWholePage() {
        String query = DETAIL.replace("'province',", "");
        String id = published(table("w1", query, calc("大区总额", "fixed", "area")));
        WidgetData d = service.data(ADMIN, id, "w1", drill("华东"));
        assertThat(d.notices()).hasSize(1);
        assertThat(d.result().rows()).hasSize(d.result().rowCount());
    }

    @Test
    void maskedGroupsAreNotCalculated() {
        Widget w = table("w1", DETAIL, calc("占比", "share"), calc("省内排名", "rank", "province"));
        var usable =
                WidgetCalculations.usable(
                        w,
                        java.util.Objects.requireNonNull(w.query()),
                        Set.of("province"),
                        fx.semantics.current());
        assertThat(usable.calculations()).extracting(Calculation::label).containsExactly("占比");
        assertThat(usable.notices()).containsExactly("「省份」对你脱敏，不能用于分组，计算字段「省内排名」不显示");
    }

    @Test
    void downloadsHoldTheCalculatedColumns() {
        String id = published(table("w1", DETAIL, calc("占比", "share"), calc("gmv", "rank")));
        WidgetData d = service.data(ALICE, id, "w1", FilterState.NONE);
        var stored = fx.queries.result(d.result().resultId(), ALICE);
        assertThat(stored.rows()).hasSize(d.result().rows().size());
        // 与已有列重名的字段保留列键，不覆盖指标。
        assertThat(stored.rows().getFirst().keySet())
                .containsExactly("area", "province", "channel", "gmv", "占比", "calc_5");
    }

    @Test
    void theAnalysisRowLimitSurvivesAndPlainTablesKeepTheirs() {
        var model = fx.semantics.current();
        Widget w = DashboardRules.normalize(table("w1", DETAIL, calc("占比", "share")), model);
        assertThat(java.util.Objects.requireNonNull(w.query()).limit()).isEqualTo(500);
        assertThat(w.withId("w2").calculations()).isEqualTo(w.calculations());
        Widget plain = DashboardRules.normalize(fx.widget("w1", "table", DETAIL), model);
        assertThat(java.util.Objects.requireNonNull(plain.query()).limit()).isEqualTo(200);
    }

    @Test
    void invalidCalculationsAreRefusedWithAReason() {
        refused(with(fx.widget("w1", "bar", BY_AREA), "bar", calc("占比", "share")), "不分组的降序排名");
        refused(
                with(DashboardFixture.text("w1", "说明"), "text", calc("占比", "share")),
                "不能在指标卡或文本组件");
        refused(table("w1", BY_AREA, calc("占比", "share", "channel")), "分组只能使用");
        refused(table("w1", BY_AREA, calc("占比", "share", "period")), "分组只能使用");
        refused(
                table("w1", BY_AREA, new Calculation("占比", "uv", "share", List.of(), null)),
                "未选择的指标");
        refused(table("w1", BY_AREA, calc("占比", "share"), calc("占比", "rank")), "唯一");
        refused(table("w1", BY_AREA.replace("100", "1001"), calc("占比", "share")), "最多 1000 行");
        refused(
                table(
                        "w1",
                        BY_AREA.replace("['gmv']", "[{'metric':'gmv','alias':'销售额'}]"),
                        calc("a", "sum")),
                "未选择的指标");
        refused(
                table(
                        "w1",
                        BY_AREA.replace(
                                "'limit'", "'having':{'field':'gmv','op':'gt','value':1},'limit'"),
                        calc("总额", "fixed")),
                "不能同时设置指标条件");
    }

    private static final String DAILY =
            "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'},'grain':'day'},"
                    + "'order_by':[{'field':'period','desc':false}],'limit':1000}";

    @Test
    void linesDrawRunningTotalsOfTheViewersRows() {
        Widget line = with(fx.widget("w1", "line", DAILY), "line", calc("累计", "running"));
        String id = published(line);
        WidgetData all = service.data(ADMIN, id, "w1", FilterState.NONE);
        WidgetData east = service.data(ALICE, id, "w1", FilterState.NONE);
        for (WidgetData d : List.of(all, east)) {
            String column = column(d, "累计");
            assertThat(d.result().rows()).hasSize(7);
            assertThat(number(d.result().rows().getLast(), column))
                    .isCloseTo(sum(d, "gmv"), within(0.05));
        }
        assertThat(sum(east, "gmv")).isLessThan(sum(all, "gmv"));
        // 图表也沿用分析的行数，否则累计会缺少后面的日期。
        Widget kept = DashboardRules.normalize(line, fx.semantics.current());
        assertThat(java.util.Objects.requireNonNull(kept.query()).limit()).isEqualTo(1000);
    }

    @Test
    void lineFieldsAreDroppedWhenTheirDimensionIsDrilled() {
        String byArea = DAILY.replace("'time'", "'dimensions':['area'],'time'");
        String id =
                published(
                        with(
                                fx.widget("w1", "line", byArea),
                                "line",
                                calc("累计", "running", "area")));
        WidgetData d = service.data(ADMIN, id, "w1", drill("华东"));
        assertThat(d.result().columns()).noneMatch(c -> c.label().equals("累计"));
        assertThat(d.notices()).singleElement().asString().contains("「累计」暂不显示");
    }

    @Test
    void chartsOnlyTakeFieldsTheyCanDraw() {
        DashboardRules.validateWidget(
                with(fx.widget("w1", "bar", BY_AREA), "bar", calc("排名", "rank")));
        refused(
                with(fx.widget("w1", "bar", BY_AREA), "bar", calc("排名", "rank", "area")),
                "不分组的降序排名");
        refused(with(fx.widget("w1", "line", DAILY), "line", calc("占比", "share")), "累计或移动平均");
        refused(
                with(fx.widget("w1", "line", DAILY), "line", calc("累计", "running", "period")),
                "累计或移动平均");
        String bySize = DAILY.replace("'field':'period','desc':false", "'field':'gmv','desc':true");
        refused(with(fx.widget("w1", "line", bySize), "line", calc("累计", "running")), "按时间升序");
    }

    private static void refused(Widget w, String reason) {
        assertThatThrownBy(() -> DashboardRules.validateWidget(w)).hasMessageContaining(reason);
    }
}
