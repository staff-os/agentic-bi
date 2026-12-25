package io.staffos.dashboard;

import static io.staffos.dashboard.DashboardFixture.ADMIN;
import static io.staffos.dashboard.DashboardFixture.ALICE;
import static io.staffos.dashboard.DashboardFixture.BOB;
import static io.staffos.dashboard.DashboardFixture.GUEST;
import static io.staffos.dashboard.DashboardFixture.OTHER_TENANT;
import static io.staffos.dashboard.DashboardFixture.SUPPLY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.dashboard.DashboardRecord.Status;
import io.staffos.dashboard.DashboardRecord.Visibility;
import io.staffos.dashboard.DashboardSpec.DimensionFilter;
import io.staffos.dashboard.DashboardSpec.Filters;
import io.staffos.dashboard.DashboardSpec.TimeFilter;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class DashboardServiceTest {
    final DashboardFixture fx = new DashboardFixture();
    final DashboardService service = fx.service;

    private static final String GMV_LAST_WEEK =
            "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'},'compare':['wow']}}";
    private static final String GMV_BY_CHANNEL =
            "{'metrics':['gmv'],'dimensions':['channel'],'time':{'range':{'relative':'last_week'}}}";
    private static final String GMV_BY_AREA =
            "{'metrics':['gmv'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}}}";
    private static final String STOCK_BY_CATEGORY =
            "{'metrics':['stock_qty'],'dimensions':['category'],'time':{'range':{'relative':'last_week'}}}";

    private DashboardSpec weekly(Widget... widgets) {
        return new DashboardSpec(
                "经营周报",
                "例会用",
                new Filters(
                        new TimeFilter(new TimeRange("last_week", null, null, null)),
                        List.of(
                                new DimensionFilter("area", List.of()),
                                new DimensionFilter("channel", List.of()))),
                List.of(widgets));
    }

    /** alice builds and publishes a shared dashboard; returns its id. */
    private String published(DashboardSpec spec) {
        return published(ALICE, spec);
    }

    private String published(io.staffos.common.Scope owner, DashboardSpec spec) {
        DashboardRecord r = service.create(owner, "经营周报", null);
        r = service.save(owner, r.id(), r.version(), spec);
        r = service.setVisibility(owner, r.id(), Visibility.TENANT);
        return service.publish(owner, r.id(), r.version()).id();
    }

    private static Set<Object> values(DashboardService.WidgetData d, String column) {
        return d.result().rows().stream().map(row -> row.get(column)).collect(Collectors.toSet());
    }

    @Test
    void createSavePublishAndList() {
        DashboardRecord r = service.create(ALICE, " 经营周报 ", "例会用");
        assertThat(r.id()).startsWith("db_");
        assertThat(r.status()).isEqualTo(Status.DRAFT);
        assertThat(r.draft().title()).isEqualTo("经营周报");

        r = service.save(ALICE, r.id(), r.version(), weekly(fx.widget("w1", "kpi", GMV_LAST_WEEK)));
        Widget w = r.draft().widgets().get(0);
        assertThat(w.title()).isEqualTo("上周GMV");
        assertThat(r.version()).isEqualTo(1);

        r = service.publish(ALICE, r.id(), r.version());
        assertThat(r.status()).isEqualTo(Status.PUBLISHED);
        assertThat(r.publishedVersion()).isEqualTo(1);
        assertThat(r.published()).isEqualTo(r.draft());

        r =
                service.save(
                        ALICE,
                        r.id(),
                        r.version(),
                        weekly(
                                fx.widget("w1", "kpi", GMV_LAST_WEEK),
                                DashboardFixture.text("t1", "T+1 更新")));
        assertThat(r.status()).isEqualTo(Status.CHANGED);
        assertThat(r.published().widgets()).hasSize(1);

        assertThat(service.list(ALICE))
                .singleElement()
                .satisfies(s -> {
                    assertThat(s.canEdit()).isTrue();
                    assertThat(s.widgets()).isEqualTo(2);
                });
    }

    @Test
    void viewersSeeOnlySharedPublishedVersions() {
        DashboardRecord r = service.create(ALICE, "私有看板", null);
        assertThat(service.list(BOB)).isEmpty();
        assertThatThrownBy(() -> service.get(BOB, r.id()))
                .isInstanceOf(BiException.class)
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.NOT_FOUND);

        // Shared but never published: still hidden.
        service.setVisibility(ALICE, r.id(), Visibility.TENANT);
        assertThat(service.list(GUEST)).isEmpty();

        String id = published(weekly(fx.widget("w1", "kpi", GMV_LAST_WEEK)));
        assertThat(service.list(GUEST))
                .extracting(DashboardService.DashboardSummary::id)
                .contains(id);
        DashboardService.DashboardView v = service.get(GUEST, id);
        assertThat(v.canEdit()).isFalse();
        assertThat(v.draft()).isNull();
        assertThat(v.published()).isNotNull();
        assertThat(v.rowFiltered()).containsEntry("area", List.of("华东"));

        assertThatThrownBy(() -> service.get(OTHER_TENANT, id))
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.NOT_FOUND);
        assertThat(service.get(ADMIN, id).canEdit()).isTrue();
    }

    @Test
    void onlyOwnerAndAdminEdit() {
        String id = published(weekly(fx.widget("w1", "kpi", GMV_LAST_WEEK)));
        long version = service.get(ALICE, id).version();
        assertThatThrownBy(() -> service.save(BOB, id, version, weekly()))
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.PERMISSION_DENIED);
        assertThatThrownBy(() -> service.delete(BOB, id))
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.PERMISSION_DENIED);
        assertThatThrownBy(() -> service.create(GUEST, "x", null))
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.PERMISSION_DENIED);
        service.save(ADMIN, id, version, weekly(fx.widget("w1", "kpi", GMV_LAST_WEEK)));
        service.delete(ADMIN, id);
        assertThat(service.list(ALICE)).isEmpty();
    }

    @Test
    void staleVersionConflicts() {
        DashboardRecord r = service.create(ALICE, "看板", null);
        service.save(ALICE, r.id(), r.version(), weekly());
        assertThatThrownBy(() -> service.save(ALICE, r.id(), r.version(), weekly()))
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.CONFLICT);
    }

    @Test
    void publishNeedsWidgets() {
        DashboardRecord r = service.create(ALICE, "空看板", null);
        assertThatThrownBy(() -> service.publish(ALICE, r.id(), r.version()))
                .hasMessageContaining("还没有组件");
    }

    @Test
    void widgetsThatDoNotCompileAreRejectedWithTheirName() {
        DashboardRecord r = service.create(ALICE, "看板", null);
        Widget bad = fx.widget("w1", "kpi", GMV_LAST_WEEK);
        Widget renamed =
                new Widget(
                        "w1",
                        "kpi",
                        "库存",
                        fx.query(
                                "{'metrics':['stock_qty'],'time':{'range':{'relative':'last_week'}}}"),
                        null,
                        bad.layout(),
                        true,
                        true);
        // alice may not see the supply domain.
        assertThatThrownBy(() -> service.save(ALICE, r.id(), r.version(), weekly(renamed)))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("组件「库存」")
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.PERMISSION_DENIED);
    }

    @Test
    void eachViewerSeesTheirOwnRows() {
        String id = published(weekly(fx.widget("w1", "bar", GMV_BY_AREA)));
        assertThat(values(service.data(ALICE, id, "w1", FilterState.NONE), "area"))
                .containsExactly("华东");
        assertThat(values(service.data(BOB, id, "w1", FilterState.NONE), "area"))
                .containsExactly("华南");
        assertThat(values(service.data(ADMIN, id, "w1", FilterState.NONE), "area"))
                .containsExactlyInAnyOrder("华东", "华南", "华北");
    }

    @Test
    void dimensionFiltersApplyWhereTheDatasetCarriesTheDimension() {
        String id =
                published(
                        SUPPLY,
                        weekly(
                                fx.widget("w1", "bar", GMV_BY_CHANNEL),
                                fx.widget("w2", "bar", STOCK_BY_CATEGORY)));
        FilterState live =
                new FilterState(null, Map.of("channel", List.of("直播")), Map.of(), false, false);
        DashboardService.WidgetData gmv = service.data(SUPPLY, id, "w1", live);
        assertThat(gmv.applied()).containsExactly("channel");
        assertThat(values(gmv, "channel")).containsExactly("直播");

        DashboardService.WidgetData stock = service.data(SUPPLY, id, "w2", live);
        assertThat(stock.ignored()).containsExactly("channel");
        assertThat(stock.result().rows()).isNotEmpty();

        // alice may open the shared dashboard but not the supply domain: that one widget says so,
        // the other still loads.
        assertThat(service.data(ALICE, id, "w1", FilterState.NONE).result().rows()).isNotEmpty();
        assertThatThrownBy(() -> service.data(ALICE, id, "w2", FilterState.NONE))
                .isInstanceOf(BiException.class)
                .hasMessage("你没有查看这个组件数据的权限")
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.PERMISSION_DENIED);
    }

    @Test
    void linkageNarrowsOtherWidgetsOnly() {
        String id =
                published(
                        weekly(
                                fx.widget("w1", "bar", GMV_BY_CHANNEL),
                                fx.widget("w2", "bar", GMV_BY_AREA)));
        FilterState state =
                new FilterState(
                        null,
                        Map.of("area", List.of("华东", "华南")),
                        Map.of("area", List.of("华南")),
                        false,
                        false);
        assertThat(values(service.data(ADMIN, id, "w2", state), "area"))
                .containsExactlyInAnyOrder("华东", "华南");
        // The by-channel chart is narrowed to 华南 by the click on the by-area chart...
        FilterState click =
                new FilterState(null, Map.of(), Map.of("area", List.of("华南")), false, false);
        assertThat(service.data(ADMIN, id, "w1", click).applied()).containsExactly("area");
        // ...while the by-area chart that shows the choice keeps every area.
        assertThat(values(service.data(ADMIN, id, "w2", click), "area"))
                .containsExactlyInAnyOrder("华东", "华南", "华北");
    }

    @Test
    void timeFilterReplacesTheRangeOfFollowingWidgets() {
        Widget follows = fx.widget("w1", "kpi", GMV_LAST_WEEK);
        Widget fixed =
                new Widget(
                        "w2",
                        "kpi",
                        "",
                        fx.query(GMV_LAST_WEEK),
                        null,
                        follows.layout(),
                        false,
                        false);
        String id = published(weekly(follows, fixed));
        FilterState yesterday =
                new FilterState(
                        new TimeRange("yesterday", null, null, null),
                        Map.of(),
                        Map.of(),
                        false,
                        false);
        DashboardService.WidgetData a = service.data(ADMIN, id, "w1", yesterday);
        DashboardService.WidgetData b = service.data(ADMIN, id, "w2", yesterday);
        assertThat(a.timeFollowed()).isTrue();
        assertThat(b.timeFollowed()).isFalse();
        assertThat(a.result().rows().get(0).get("gmv"))
                .isNotEqualTo(b.result().rows().get(0).get("gmv"));
    }

    @Test
    void stateCannotFilterOnDimensionsTheDashboardDoesNotOffer() {
        String id = published(weekly(fx.widget("w1", "kpi", GMV_LAST_WEEK)));
        FilterState probe =
                new FilterState(null, Map.of("province", List.of("上海")), Map.of(), false, false);
        assertThatThrownBy(() -> service.data(ALICE, id, "w1", probe))
                .hasMessageContaining("没有「province」筛选器");
        FilterState link =
                new FilterState(null, Map.of(), Map.of("province", List.of("上海")), false, false);
        assertThatThrownBy(() -> service.data(ALICE, id, "w1", link)).hasMessageContaining("联动");
    }

    @Test
    void draftDataIsForEditorsOnly() {
        String id = published(weekly(fx.widget("w1", "kpi", GMV_LAST_WEEK)));
        FilterState draft = new FilterState(null, Map.of(), Map.of(), false, true);
        assertThat(service.data(ALICE, id, "w1", draft).result().rows()).hasSize(1);
        assertThatThrownBy(() -> service.data(GUEST, id, "w1", draft))
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.PERMISSION_DENIED);
        assertThatThrownBy(() -> service.data(GUEST, id, "nope", FilterState.NONE))
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void refreshBypassesTheCache() {
        String id = published(weekly(fx.widget("w1", "kpi", GMV_LAST_WEEK)));
        service.data(ALICE, id, "w1", FilterState.NONE);
        assertThat(service.data(ALICE, id, "w1", FilterState.NONE).result().cached()).isTrue();
        FilterState refresh = new FilterState(null, Map.of(), Map.of(), true, false);
        assertThat(service.data(ALICE, id, "w1", refresh).result().cached()).isFalse();
    }

    @Test
    void filterValuesFollowRowPolicies() {
        String id = published(weekly(fx.widget("w1", "kpi", GMV_LAST_WEEK)));
        assertThat(service.filterValues(ALICE, id, "area")).containsExactly("华东");
        assertThat(service.filterValues(ADMIN, id, "area")).containsExactly("华东", "华南", "华北");
        assertThat(service.filterValues(GUEST, id, "channel")).contains("直播", "搜索");
        // The owner may look up any dimension while setting filters up; others only the
        // dashboard's.
        assertThat(service.filterValues(ALICE, id, "province")).isNotEmpty();
        assertThatThrownBy(() -> service.filterValues(BOB, id, "province"))
                .hasMessageContaining("没有「province」筛选器");
        assertThatThrownBy(() -> service.filterValues(ALICE, id, "nope"))
                .hasMessageContaining("维度不存在");
    }

    @Test
    void addWidgetAppendsToTheDraftWithAFreshId() {
        DashboardRecord r = service.create(ALICE, "看板", null);
        r = service.addWidget(ALICE, r.id(), fx.widget("ignored", "bar", GMV_BY_CHANNEL));
        r = service.addWidget(ALICE, r.id(), fx.widget("ignored", "bar", GMV_BY_CHANNEL));
        assertThat(r.draft().widgets()).hasSize(2);
        assertThat(r.draft().widgets().get(0).id())
                .startsWith("w")
                .isNotEqualTo(r.draft().widgets().get(1).id());
        assertThat(r.draft().widgets().get(0).title()).isEqualTo("上周各渠道GMV");
    }

    @Test
    void previewRunsAnUnsavedWidget() {
        DashboardService.WidgetData d = service.preview(ALICE, fx.widget("x", "bar", GMV_BY_AREA));
        assertThat(values(d, "area")).containsExactly("华东");
        assertThatThrownBy(() -> service.preview(GUEST, fx.widget("x", "bar", GMV_BY_AREA)))
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.PERMISSION_DENIED);
    }

    @Test
    void impactListsDashboardsUsingAMetric() {
        published(weekly(fx.widget("w1", "kpi", GMV_LAST_WEEK)));
        assertThat(service.assetsUsing("gmv", DashboardFixture.TENANT))
                .singleElement()
                .asString()
                .startsWith("看板：经营周报");
        assertThat(service.assetsUsing("stock_qty", DashboardFixture.TENANT)).isEmpty();
    }

    @Test
    void textWidgetsHaveNoData() {
        String id =
                published(
                        weekly(
                                fx.widget("w1", "kpi", GMV_LAST_WEEK),
                                DashboardFixture.text("t1", "说明")));
        assertThatThrownBy(() -> service.data(ALICE, id, "t1", FilterState.NONE))
                .hasMessageContaining("文本组件");
    }
}
