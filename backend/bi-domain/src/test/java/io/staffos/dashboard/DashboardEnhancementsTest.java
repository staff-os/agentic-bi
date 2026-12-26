package io.staffos.dashboard;

import static io.staffos.dashboard.DashboardFixture.ADMIN;
import static io.staffos.dashboard.DashboardFixture.ALICE;
import static io.staffos.dashboard.DashboardFixture.SUPPLY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.dashboard.DashboardRecord.Visibility;
import io.staffos.dashboard.DashboardService.ExportFile;
import io.staffos.dashboard.DashboardService.WidgetData;
import io.staffos.dashboard.DashboardSpec.DimensionFilter;
import io.staffos.dashboard.DashboardSpec.Filters;
import io.staffos.dashboard.DashboardSpec.TimeFilter;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;

/** Automatic reload, drill-down and the Excel export. */
class DashboardEnhancementsTest {
    final DashboardFixture fx = new DashboardFixture();
    final DashboardService service = fx.service;

    private static final String GMV_LAST_WEEK =
            "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'},'compare':['wow']}}";
    private static final String GMV_BY_AREA =
            "{'metrics':['gmv'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}},"
                    + "'order_by':[{'field':'area','desc':false}]}";
    private static final String GMV_BY_CHANNEL =
            "{'metrics':['gmv'],'dimensions':['channel'],'time':{'range':{'relative':'last_week'}}}";
    private static final String STOCK_BY_CATEGORY =
            "{'metrics':['stock_qty'],'dimensions':['category'],'time':{'range':{'relative':'last_week'}}}";
    private static final Set<String> EAST = Set.of("上海", "浙江", "江苏");

    private DashboardSpec weekly(int autoRefresh, Widget... widgets) {
        return new DashboardSpec(
                "经营/周报",
                "",
                new Filters(
                        new TimeFilter(new TimeRange("last_week", null, null, null)),
                        List.of(new DimensionFilter("area", List.of()))),
                List.of(widgets),
                autoRefresh);
    }

    private String published(Scope owner, DashboardSpec spec) {
        DashboardRecord r = service.create(owner, "经营周报", null);
        r = service.save(owner, r.id(), r.version(), spec);
        r = service.setVisibility(owner, r.id(), Visibility.TENANT);
        return service.publish(owner, r.id(), r.version()).id();
    }

    private static FilterState drill(DrillStep... steps) {
        return FilterState.NONE.withDrill(List.of(steps));
    }

    private static DrillStep step(String dimension, String value) {
        return new DrillStep(dimension, value, null);
    }

    private static Set<Object> values(WidgetData d, String column) {
        return d.result().rows().stream().map(row -> row.get(column)).collect(Collectors.toSet());
    }

    private static String message(Runnable r) {
        try {
            r.run();
        } catch (BiException e) {
            assertThat(e.code()).isEqualTo(ErrorCode.INVALID_REQUEST);
            return e.getMessage();
        }
        throw new AssertionError("expected a refusal");
    }

    // ------------------------------------------------------------------ automatic reload

    @Test
    void autoRefreshIsSavedPublishedAndLimitedToTheOfferedIntervals() {
        String id = published(ALICE, weekly(15, fx.widget("w1", "kpi", GMV_LAST_WEEK)));
        assertThat(service.get(ALICE, id).published().autoRefresh()).isEqualTo(15);

        DashboardRecord r = service.create(ALICE, "试试", null);
        assertThatThrownBy(() ->
                        service.save(
                                ALICE,
                                r.id(),
                                r.version(),
                                weekly(7, fx.widget("w1", "kpi", GMV_LAST_WEEK))))
                .isInstanceOf(BiException.class)
                .hasMessage("自动刷新只能是关闭或每 5/15/30/60 分钟");
    }

    @Test
    void theCodecReadsAndWritesAutoRefresh() {
        DashboardCodec codec = new DashboardCodec(fx.queries.parser());
        DashboardSpec spec = codec.read("{\"title\":\"日报\",\"autoRefresh\":30,\"widgets\":[]}");
        assertThat(spec.autoRefresh()).isEqualTo(30);
        assertThat(codec.write(spec)).contains("\"autoRefresh\":30");
        assertThat(codec.read("{\"title\":\"日报\"}").autoRefresh()).isZero();
        assertThatThrownBy(() -> codec.read("{\"title\":\"日报\",\"autoRefresh\":\"15\"}"))
                .hasMessage("自动刷新间隔必须是整数分钟");
    }

    @Test
    void theCodecReadsDrillPaths() {
        DashboardCodec codec = new DashboardCodec(fx.queries.parser());
        FilterState state =
                codec.state(
                        codec.tree(
                                "{\"drill\":[{\"dimension\":\"area\",\"value\":\"华东\",\"to\":\"province\"}]}"));
        assertThat(state.drill()).containsExactly(new DrillStep("area", "华东", "province"));
        assertThat(codec.drills(codec.tree("{\"w2\":[{\"dimension\":\"area\",\"value\":\"华东\"}]}")))
                .containsEntry("w2", List.of(new DrillStep("area", "华东", null)));
        assertThat(codec.drills(null)).isEmpty();
        assertThatThrownBy(() ->
                        codec.state(
                                codec.tree(
                                        "{\"drill\":[{\"dimension\":\"a\",\"value\":\"1\"},"
                                                + "{\"dimension\":\"b\",\"value\":\"2\"},"
                                                + "{\"dimension\":\"c\",\"value\":\"3\"},"
                                                + "{\"dimension\":\"d\",\"value\":\"4\"},"
                                                + "{\"dimension\":\"e\",\"value\":\"5\"},"
                                                + "{\"dimension\":\"f\",\"value\":\"6\"}]}")))
                .hasMessage("最多下钻 5 层");
        assertThatThrownBy(() ->
                        codec.state(
                                codec.tree("{\"drill\":[{\"dimension\":\"a\",\"level\":\"1\"}]}")))
                .hasMessageContaining("不支持字段 level");
    }

    @Test
    void theCodecReadsExportRequests() {
        DashboardCodec codec = new DashboardCodec(fx.queries.parser());
        DashboardCodec.ExportRequest r =
                codec.exportRequest(
                        codec.tree(
                                "{\"time\":{\"relative\":\"last_week\"},\"dimensions\":{\"area\":[\"华东\"]},"
                                    + "\"draft\":true,\"drill\":{\"w1\":[{\"dimension\":\"area\",\"value\":\"华东\"}]}}"));
        assertThat(r.state().time()).isNotNull();
        assertThat(r.state().dimensions()).containsEntry("area", List.of("华东"));
        assertThat(r.state().draft()).isTrue();
        assertThat(r.state().refresh()).isFalse();
        assertThat(r.drill()).containsOnlyKeys("w1");
        assertThat(codec.exportRequest(null).drill()).isEmpty();
        assertThat(codec.exportRequest(codec.tree("{}")).state().time()).isNull();
        assertThatThrownBy(() -> codec.exportRequest(codec.tree("{\"refresh\":true}")))
                .hasMessage("export 不支持字段 refresh");
    }

    // ------------------------------------------------------------------ drill-down

    @Test
    void drillingIntoAnAreaShowsItsProvinces() {
        String id = published(ADMIN, weekly(0, fx.widget("w1", "bar", GMV_BY_AREA)));
        WidgetData d = service.data(ADMIN, id, "w1", drill(step("area", "华东")));

        assertThat(d.drill()).isNotNull();
        assertThat(d.drill().at()).isEqualTo("province");
        assertThat(d.drill().path()).containsExactly(new DrillStep("area", "华东", "province"));
        assertThat(values(d, "province")).isNotEmpty().allMatch(EAST::contains);
        assertThat(d.result().columns()).noneMatch(c -> c.name().equals("area"));

        // Without a drill-down the widget is unchanged.
        WidgetData plain = service.data(ADMIN, id, "w1", FilterState.NONE);
        assertThat(plain.drill()).isNull();
        assertThat(values(plain, "area")).containsExactlyInAnyOrder("华东", "华南", "华北");
    }

    @Test
    void aDrilledValueReplacesTheDashboardFilterOnTheSameDimension() {
        String id = published(ADMIN, weekly(0, fx.widget("w1", "bar", GMV_BY_AREA)));
        FilterState south =
                new FilterState(null, Map.of("area", List.of("华南")), Map.of(), false, false)
                        .withDrill(List.of(step("area", "华东")));
        WidgetData d = service.data(ADMIN, id, "w1", south);
        assertThat(values(d, "province")).isNotEmpty().allMatch(EAST::contains);
        assertThat(d.applied()).doesNotContain("area");
    }

    @Test
    void drillingStillFollowsRowPermissions() {
        String id = published(ADMIN, weekly(0, fx.widget("w1", "bar", GMV_BY_AREA)));
        // alice sees 华东 only: drilling into 华南 finds nothing, into 华东 her provinces.
        assertThat(service.data(ALICE, id, "w1", drill(step("area", "华南"))).result().rows())
                .isEmpty();
        assertThat(values(service.data(ALICE, id, "w1", drill(step("area", "华东"))), "province"))
                .isNotEmpty()
                .allMatch(EAST::contains);
    }

    @Test
    void drillPathsAreChecked() {
        String id =
                published(
                        ADMIN,
                        weekly(
                                0,
                                fx.widget("w1", "bar", GMV_BY_AREA),
                                fx.widget("w2", "kpi", GMV_LAST_WEEK),
                                fx.widget("w3", "bar", GMV_BY_CHANNEL)));
        assertThat(message(() -> service.data(ADMIN, id, "w2", drill(step("area", "华东")))))
                .isEqualTo("这个组件不按「大区」展示，不能从这里下钻");
        assertThat(message(() -> service.data(ADMIN, id, "w3", drill(step("channel", "直播")))))
                .isEqualTo("「渠道」没有可下钻的下级维度");
        assertThat(
                        message(() ->
                                service.data(
                                        ADMIN,
                                        id,
                                        "w1",
                                        drill(step("area", "华东"), step("channel", "直播")))))
                .isEqualTo("下钻路径不连续：「渠道」不是上一层展示的维度");
        assertThat(
                        message(() ->
                                service.data(
                                        ADMIN,
                                        id,
                                        "w1",
                                        drill(step("area", "华东"), step("province", "上海")))))
                .isEqualTo("「省份」没有可下钻的下级维度");
        assertThat(message(() -> service.data(ADMIN, id, "w1", drill(step("area", " ")))))
                .isEqualTo("下钻的取值不能为空");
        assertThat(
                        message(() ->
                                service.data(
                                        ADMIN,
                                        id,
                                        "w1",
                                        drill(new DrillStep("area", "华东", "area")))))
                .isEqualTo("「大区」已在展示或已经下钻过，请选择其他维度");
        assertThat(
                        message(() ->
                                service.data(
                                        ADMIN,
                                        id,
                                        "w1",
                                        drill(new DrillStep("area", "华东", "missing")))))
                .isEqualTo("这个组件的数据没有「missing」，不能按它下钻");
        assertThat(
                        message(() ->
                                service.data(
                                        ADMIN,
                                        id,
                                        "w1",
                                        drill(
                                                step("a", "1"),
                                                step("b", "2"),
                                                step("c", "3"),
                                                step("d", "4"),
                                                step("e", "5"),
                                                step("f", "6")))))
                .isEqualTo("最多下钻 5 层");
        // Naming the child explicitly works the same as leaving it out.
        assertThat(
                        service.data(ADMIN, id, "w1", drill(new DrillStep("大区", "华东", "省份")))
                                .drill()
                                .at())
                .isEqualTo("province");
    }

    @Test
    void anyOtherDimensionOfTheDataCanBeDrilledTo() {
        String id = published(ADMIN, weekly(0, fx.widget("w1", "bar", GMV_BY_AREA)));
        WidgetData all = service.data(ADMIN, id, "w1", FilterState.NONE);
        assertThat(all.options()).isNotNull();
        assertThat(all.options().from()).containsExactly("area");
        assertThat(all.options().to())
                .startsWith("province")
                .contains("channel")
                .doesNotContain("area");

        WidgetData channels =
                service.data(ADMIN, id, "w1", drill(new DrillStep("area", "华东", "channel")));
        assertThat(channels.drill().at()).isEqualTo("channel");
        assertThat(values(channels, "channel")).contains("直播").doesNotContain("华东");
        assertThat(channels.options().from()).containsExactly("channel");
        assertThat(channels.options().to()).contains("province").doesNotContain("area", "channel");

        // 继续下钻时，之前点过的取值都保留。
        WidgetData provinces =
                service.data(
                        ADMIN,
                        id,
                        "w1",
                        drill(
                                new DrillStep("area", "华东", "channel"),
                                new DrillStep("channel", "直播", "province")));
        assertThat(values(provinces, "province")).isNotEmpty().allMatch(EAST::contains);
        assertThat(
                        message(() ->
                                service.data(
                                        ADMIN,
                                        id,
                                        "w1",
                                        drill(
                                                new DrillStep("area", "华东", "channel"),
                                                new DrillStep("channel", "直播", "area")))))
                .isEqualTo("「大区」已在展示或已经下钻过，请选择其他维度");
        // 指标卡没有可以点击的取值。
        String kpi = published(ADMIN, weekly(0, fx.widget("w1", "kpi", GMV_LAST_WEEK)));
        assertThat(service.data(ADMIN, kpi, "w1", FilterState.NONE).options()).isNull();
    }

    // ------------------------------------------------------------------ jumps

    private static Widget leading(Widget w, String to) {
        return new Widget(
                w.id(),
                w.kind(),
                w.title(),
                w.query(),
                w.text(),
                w.layout(),
                w.followTime(),
                w.linkage(),
                w.calculations(),
                w.pivot(),
                new DashboardSpec.Jump(to),
                null);
    }

    @Test
    void aWidgetLeadsOnlyToDashboardsTheViewerCanOpen() {
        String target = published(ADMIN, weekly(0, fx.widget("w1", "bar", GMV_BY_CHANNEL)));
        String id =
                published(ADMIN, weekly(0, leading(fx.widget("w1", "bar", GMV_BY_AREA), target)));
        assertThat(service.get(ALICE, id).jumps()).containsOnlyKeys(target);
        var jump = service.get(ALICE, id).jumps().get(target);
        assertThat(jump.time()).isTrue();
        assertThat(jump.dimensions()).contains("area");
        // 内容往返不丢失跳转设置。
        DashboardSpec spec = service.get(ADMIN, id).published();
        DashboardCodec codec = new DashboardCodec(fx.queries.parser());
        assertThat(codec.read(codec.write(spec))).isEqualTo(spec);

        service.setVisibility(ADMIN, target, DashboardRecord.Visibility.PRIVATE);
        assertThat(service.get(ALICE, id).jumps()).isEmpty();
        assertThat(service.get(ADMIN, id).jumps()).containsOnlyKeys(target);

        // 目标删除后，看板照常打开和修改，重新发布时才要求处理。
        service.delete(ADMIN, target);
        assertThat(service.get(ADMIN, id).jumps()).isEmpty();
        var record = service.get(ADMIN, id);
        long version = service.save(ADMIN, id, record.version(), record.draft()).version();
        assertThat(message(() -> service.publish(ADMIN, id, version)))
                .endsWith("要跳转的看板不存在或你没有查看权限");
    }

    @Test
    void jumpsAreCheckedWhenTheyAreSet() {
        String id = published(ADMIN, weekly(0, fx.widget("w1", "bar", GMV_BY_AREA)));
        long version = service.get(ADMIN, id).version();
        Widget w = fx.widget("w1", "bar", GMV_BY_AREA);
        assertThat(message(() -> service.save(ADMIN, id, version, weekly(0, leading(w, id)))))
                .endsWith("不能跳转到当前看板");
        assertThat(
                        message(() ->
                                service.save(ADMIN, id, version, weekly(0, leading(w, "db_none")))))
                .endsWith("要跳转的看板不存在或你没有查看权限");
        String draft = service.create(ADMIN, "只有草稿", null).id();
        assertThat(message(() -> service.save(ADMIN, id, version, weekly(0, leading(w, draft)))))
                .endsWith("要跳转的看板还没有发布");
        Widget text = leading(DashboardFixture.text("t1", "说明"), draft);
        assertThat(message(() -> DashboardRules.validateWidget(text))).isEqualTo("文本组件不能设置跳转");
    }

    @Test
    void childDimensionsComeFromTheSemanticLayer() {
        var model = fx.semantics.current();
        assertThat(WidgetQueries.children(model, "area", List.of("ds_trade"))).contains("province");
        assertThat(WidgetQueries.children(model, "channel", List.of("ds_trade"))).isEmpty();
        assertThat(WidgetQueries.children(model, "area", List.of())).isEmpty();
    }

    // ------------------------------------------------------------------ export

    @Test
    void exportWritesASummaryAndOneSheetPerDataWidget() throws IOException {
        String id =
                published(
                        SUPPLY,
                        weekly(
                                0,
                                fx.widget("w1", "kpi", GMV_LAST_WEEK),
                                fx.widget("w2", "bar", GMV_BY_AREA),
                                DashboardFixture.text("t1", "说明文字"),
                                fx.widget("w3", "bar", STOCK_BY_CATEGORY)));

        ExportFile file =
                service.export(
                        ALICE, id, FilterState.NONE, Map.of("w2", List.of(step("area", "华东"))));
        assertThat(file.fileName()).isEqualTo("经营 周报_20261215_1000.xlsx");
        assertThat(file.widgets()).isEqualTo(3);
        // alice may not read the supply domain: that sheet says why, the rest export.
        assertThat(file.failed()).isEqualTo(1);
        assertThat(file.toString()).contains("bytes");

        Map<String, String> zip = unzip(file.content());
        assertThat(zip)
                .containsKeys(
                        "[Content_Types].xml",
                        "_rels/.rels",
                        "xl/workbook.xml",
                        "xl/_rels/workbook.xml.rels",
                        "xl/worksheets/sheet1.xml",
                        "xl/worksheets/sheet4.xml")
                .doesNotContainKey("xl/worksheets/sheet5.xml");
        assertThat(zip.get("xl/workbook.xml"))
                .contains("name=\"说明\"", "name=\"上周GMV\"", "name=\"上周各大区GMV\"");

        String summary = zip.get("xl/worksheets/sheet1.xml");
        assertThat(summary)
                .contains("经营/周报", "alice", "2026-12-15 10:00", "上周", "数据按导出人的权限计算")
                .contains("下钻：大区=华东 › 省份")
                .contains("无法导出：你没有查看这个组件数据的权限");

        String drilled = zip.get("xl/worksheets/sheet3.xml");
        assertThat(drilled).contains("下钻：大区=华东 › 省份", "省份").containsPattern("<v>[0-9.]+</v>");
        assertThat(EAST.stream().anyMatch(drilled::contains)).isTrue();
        assertThat(drilled).doesNotContain("华南");

        assertThat(zip.get("xl/worksheets/sheet4.xml")).contains("无法导出");
    }

    @Test
    void exportRejectsUnknownWidgetsAndHiddenDashboards() {
        String id = published(ADMIN, weekly(0, fx.widget("w1", "kpi", GMV_LAST_WEEK)));
        assertThatThrownBy(() ->
                        service.export(ADMIN, id, FilterState.NONE, Map.of("nope", List.of())))
                .isInstanceOf(BiException.class)
                .hasMessage("组件不存在：nope");

        DashboardRecord mine = service.create(ADMIN, "私有", null);
        assertThatThrownBy(() -> service.export(ALICE, mine.id(), FilterState.NONE, Map.of()))
                .isInstanceOf(BiException.class)
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void exportFilesCompareByContent() {
        ExportFile a = new ExportFile("a.xlsx", new byte[] {1, 2}, 1, 0);
        ExportFile b = new ExportFile("a.xlsx", new byte[] {1, 2}, 1, 0);
        assertThat(a)
                .isEqualTo(b)
                .hasSameHashCodeAs(b)
                .isNotEqualTo(new ExportFile("a.xlsx", new byte[] {3}, 1, 0));
        byte[] content = a.content();
        content[0] = 9;
        assertThat(a.content()[0]).isEqualTo((byte) 1);
    }

    static Map<String, String> unzip(byte[] bytes) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                out.put(e.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return out;
    }
}
