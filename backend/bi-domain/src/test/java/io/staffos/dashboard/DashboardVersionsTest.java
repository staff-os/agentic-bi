package io.staffos.dashboard;

import static io.staffos.dashboard.DashboardFixture.ADMIN;
import static io.staffos.dashboard.DashboardFixture.ALICE;
import static io.staffos.dashboard.DashboardFixture.BOB;
import static io.staffos.dashboard.DashboardFixture.GUEST;
import static io.staffos.dashboard.DashboardFixture.OTHER_TENANT;
import static io.staffos.dashboard.DashboardFixture.SUPPLY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.analysis.AnalysisLayout.Calculation;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.dashboard.DashboardRecord.Status;
import io.staffos.dashboard.DashboardRecord.Visibility;
import io.staffos.dashboard.DashboardService.VersionSummary;
import io.staffos.dashboard.DashboardService.VersionView;
import io.staffos.dashboard.DashboardSpec.DimensionFilter;
import io.staffos.dashboard.DashboardSpec.Filters;
import io.staffos.dashboard.DashboardSpec.TimeFilter;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import java.util.List;
import java.util.Set;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/** 看板发布版本：保存、预览、写回草稿和清理。 */
class DashboardVersionsTest {
    private static final String GMV =
            "{'metrics':['gmv'],'time':{'range':{'relative':'last_week'}}}";
    private static final String ORDERS =
            "{'metrics':['order_cnt'],'time':{'range':{'relative':'last_week'}}}";
    private static final String BY_AREA =
            "{'metrics':['gmv'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}},"
                    + "'order_by':[{'field':'gmv','desc':true}],'limit':100}";

    private static final String BY_CHANNEL =
            "{'metrics':['gmv'],'dimensions':['channel'],'time':{'range':{'relative':'last_week'}}}";

    final DashboardFixture fx = new DashboardFixture();
    final DashboardService service = fx.service;

    private static DashboardSpec spec(String title, Widget... widgets) {
        return filtered("area", title, widgets);
    }

    private static DashboardSpec filtered(String filter, String title, Widget... widgets) {
        return new DashboardSpec(
                title,
                "",
                new Filters(
                        new TimeFilter(TimeRange.relative("last_week", null)),
                        List.of(new DimensionFilter(filter, List.of()))),
                List.of(widgets),
                15);
    }

    private DashboardRecord publish(DashboardRecord r, DashboardSpec spec) {
        DashboardRecord saved = service.save(ALICE, r.id(), r.version(), spec);
        return service.publish(ALICE, saved.id(), saved.version());
    }

    /** alice 发布过两版：第 1 版是大区明细，第 2 版只剩订单数。 */
    private DashboardRecord twoVersions() {
        DashboardRecord r = service.create(ALICE, "周报", null);
        r = service.setVisibility(ALICE, r.id(), Visibility.TENANT);
        r = publish(r, spec("周报一", fx.widget("w1", "bar", BY_AREA)));
        return publish(r, spec("周报二", fx.widget("w2", "kpi", ORDERS)));
    }

    private static ErrorCode codeOf(ThrowingCallable call) {
        Throwable e = org.assertj.core.api.Assertions.catchThrowable(call);
        assertThat(e).isInstanceOf(BiException.class);
        return ((BiException) e).code();
    }

    @Test
    void everyPublishIsKeptWithItsPublisher() {
        DashboardRecord r = service.create(ALICE, "周报", null);
        assertThat(service.versions(ALICE, r.id())).isEmpty();
        r = publish(r, spec("周报一", fx.widget("w1", "bar", BY_AREA)));
        DashboardSpec first = r.published();
        r = service.save(ADMIN, r.id(), r.version(), spec("周报二", fx.widget("w2", "kpi", ORDERS)));
        // 保存草稿不产生版本。
        assertThat(service.versions(ALICE, r.id())).hasSize(1);
        r = service.publish(ADMIN, r.id(), r.version());

        assertThat(service.versions(ALICE, r.id()))
                .containsExactly(
                        new VersionSummary(2, "周报二", 1, "root", fx.clock.instant(), true),
                        new VersionSummary(1, "周报一", 1, "alice", fx.clock.instant(), false));
        VersionView old = service.version(ALICE, r.id(), 1);
        assertThat(old.content()).isEqualTo(first);
        assertThat(old.current()).isFalse();
        assertThat(old.problems()).isEmpty();
        assertThat(old.rowFiltered()).containsEntry("area", List.of("华东"));
    }

    @Test
    void restoringOnlyChangesTheDraft() {
        DashboardRecord r = twoVersions();
        DashboardSpec first = service.version(ALICE, r.id(), 1).content();

        DashboardRecord restored = service.restore(ALICE, r.id(), 1, r.version());
        assertThat(restored.draft()).isEqualTo(first);
        assertThat(restored.published()).isEqualTo(r.published());
        assertThat(restored.publishedVersion()).isEqualTo(2);
        assertThat(restored.status()).isEqualTo(Status.CHANGED);
        assertThat(service.get(GUEST, r.id()).published().title()).isEqualTo("周报二");
        assertThat(service.versions(ALICE, r.id())).hasSize(2);

        // 确认发布后成为新的一版，原来的版本不变。
        service.publish(ALICE, r.id(), restored.version());
        assertThat(service.get(GUEST, r.id()).published()).isEqualTo(first);
        assertThat(service.versions(ALICE, r.id()))
                .extracting(VersionSummary::number, VersionSummary::title, VersionSummary::current)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(3, "周报一", true),
                        org.assertj.core.groups.Tuple.tuple(2, "周报二", false),
                        org.assertj.core.groups.Tuple.tuple(1, "周报一", false));
    }

    @Test
    void calculatedFieldsSurviveHistoryAndRestore() {
        Widget w = fx.widget("w1", "table", BY_AREA);
        List<Calculation> calculations =
                List.of(new Calculation("占比", "gmv", "share", List.of(), null));
        Widget share =
                new Widget(
                        "w1", "table", "占比", w.query(), null, w.layout(), true, true, calculations);
        DashboardRecord r = publish(service.create(ALICE, "周报", null), spec("占比", share));
        r = publish(r, spec("订单", fx.widget("w2", "kpi", ORDERS)));

        assertThat(service.version(ALICE, r.id(), 1).content().widgets().getFirst().calculations())
                .isEqualTo(calculations);
        assertThat(service.versionData(ALICE, r.id(), 1, "w1", FilterState.NONE).result().columns())
                .anyMatch(c -> c.label().equals("占比"));
        assertThat(
                        service.restore(ALICE, r.id(), 1, r.version())
                                .draft()
                                .widgets()
                                .getFirst()
                                .calculations())
                .isEqualTo(calculations);
    }

    @Test
    void previewUsesTheCallersOwnPermissions() {
        DashboardRecord r = twoVersions();
        assertThat(areas(ALICE, r.id())).containsExactly("华东");
        assertThat(areas(ADMIN, r.id())).containsExactlyInAnyOrder("华东", "华南", "华北");
        assertThat(codeOf(() -> service.versionData(ALICE, r.id(), 1, "w2", FilterState.NONE)))
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    private Set<Object> areas(Scope s, String id) {
        return service.versionData(s, id, 1, "w1", FilterState.NONE).result().rows().stream()
                .map(row -> row.get("area"))
                .collect(java.util.stream.Collectors.toSet());
    }

    @Test
    void onlyEditorsReadHistory() {
        DashboardRecord r = twoVersions();
        for (Scope s : List.of(BOB, GUEST)) {
            assertThat(service.get(s, r.id()).canEdit()).isFalse();
            for (ThrowingCallable call : calls(s, r)) {
                assertThat(codeOf(call)).isEqualTo(ErrorCode.PERMISSION_DENIED);
            }
        }
        // 看不到的看板按不存在处理，不透露是否有历史。
        for (ThrowingCallable call : calls(OTHER_TENANT, r)) {
            assertThat(codeOf(call)).isIn(ErrorCode.NOT_FOUND);
        }
        service.setVisibility(ALICE, r.id(), Visibility.PRIVATE);
        assertThat(codeOf(() -> service.versions(BOB, r.id()))).isEqualTo(ErrorCode.NOT_FOUND);
        assertThat(service.versions(ADMIN, r.id())).hasSize(2);
    }

    private List<ThrowingCallable> calls(Scope s, DashboardRecord r) {
        return List.of(
                () -> service.versions(s, r.id()),
                () -> service.version(s, r.id(), 1),
                () -> service.versionData(s, r.id(), 1, "w1", FilterState.NONE),
                () -> service.restore(s, r.id(), 1, r.version()));
    }

    @Test
    void restoringOverSomeoneElsesEditConflicts() {
        DashboardRecord r = twoVersions();
        DashboardSpec edited = spec("管理员改过", fx.widget("w2", "kpi", ORDERS));
        service.save(ADMIN, r.id(), r.version(), edited);
        assertThatThrownBy(() -> service.restore(ALICE, r.id(), 1, r.version()))
                .hasMessage("看板已被修改，请刷新后再编辑")
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.CONFLICT);
        assertThat(service.get(ALICE, r.id()).draft().title()).isEqualTo("管理员改过");
    }

    @Test
    void aLostPublishRaceRecordsNothing() {
        DashboardRecord r = twoVersions();
        assertThat(codeOf(() -> service.publish(ALICE, r.id(), r.version() - 1)))
                .isEqualTo(ErrorCode.CONFLICT);
        assertThat(service.versions(ALICE, r.id())).hasSize(2);
    }

    @Test
    void removedMetricsAndDimensionsAreNamedInChinese() {
        DashboardRecord r = service.create(ALICE, "周报", null);
        r =
                publish(
                        r,
                        filtered(
                                "channel",
                                "周报一",
                                fx.widget("w1", "bar", BY_CHANNEL),
                                fx.widget("w2", "kpi", ORDERS),
                                DashboardFixture.text("t1", "说明")));
        r = publish(r, spec("周报二", fx.widget("w3", "kpi", GMV)));
        dropChannel();
        fx.semantics.update(b -> {
            b.build().metrics().stream()
                    .filter(m -> m.dependsOn().contains("order_cnt"))
                    .toList()
                    .forEach(m -> b.removeMetric(m.key()));
            return b.removeMetric("order_cnt");
        });

        String id = r.id();
        assertThat(service.version(ALICE, id, 1).problems())
                .containsExactly(
                        "筛选器「channel」：维度已不存在",
                        "组件「上周各渠道GMV」：维度「channel」已不存在",
                        "组件「上周订单数」：指标「order_cnt」已不存在");
        assertThatThrownBy(() -> service.versionData(ALICE, id, 1, "w2", FilterState.NONE))
                .hasMessage("指标「order_cnt」已不存在")
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.UNKNOWN_FIELD);

        // 仍可写入草稿，修好失效的部分再发布。
        DashboardRecord restored = service.restore(ALICE, id, 1, r.version());
        assertThat(restored.draft().widgets()).hasSize(3);
        assertThatThrownBy(() -> service.publish(ALICE, id, restored.version()))
                .hasMessage("维度不存在：channel");
        DashboardSpec noFilter =
                new DashboardSpec("周报一", "", Filters.NONE, restored.draft().widgets(), 0);
        DashboardRecord saved = service.save(ALICE, id, restored.version(), noFilter);
        assertThatThrownBy(() -> service.publish(ALICE, id, saved.version()))
                .hasMessage("组件「上周各渠道GMV」：维度「channel」已不存在");
        DashboardSpec repaired =
                new DashboardSpec(
                        "周报一",
                        "",
                        Filters.NONE,
                        List.of(restored.draft().widget("t1").orElseThrow()),
                        0);
        DashboardRecord fixed = service.save(ALICE, id, saved.version(), repaired);
        assertThat(service.publish(ALICE, id, fixed.version()).publishedVersion()).isEqualTo(3);
    }

    /** 删除「渠道」维度，数据集字段不再绑定它。 */
    private void dropChannel() {
        fx.semantics.update(b -> {
            for (Dataset ds : b.build().datasets()) {
                List<DatasetField> fields =
                        ds.fields().stream().map(DashboardVersionsTest::withoutChannel).toList();
                b.putDataset(
                        new Dataset(
                                ds.key(),
                                ds.name(),
                                ds.domain(),
                                ds.type(),
                                ds.grain(),
                                ds.dataSource(),
                                ds.baseTable(),
                                ds.baseAlias(),
                                ds.joins(),
                                ds.timeField(),
                                ds.freshnessSla(),
                                fields,
                                ds.baseSql(),
                                null,
                                List.of()));
            }
            return b.removeDimension("channel");
        });
    }

    private static DatasetField withoutChannel(DatasetField f) {
        return "channel".equals(f.dimension())
                ? new DatasetField(
                        f.key(),
                        f.expr(),
                        f.dataType(),
                        f.semanticType(),
                        f.sensitivity(),
                        null,
                        f.description(),
                        f.uses())
                : f;
    }

    @Test
    void offlineMetricsAreNamed() {
        DashboardRecord r = twoVersions();
        fx.semantics.update(
                b -> b.putMetric(b.build().metric("gmv").orElseThrow().governed("alice", true)));
        assertThat(service.version(ALICE, r.id(), 1).problems())
                .containsExactly("组件「上周各大区GMV」：指标「GMV」已下线");
    }

    @Test
    void widgetsTheOwnerMayNoLongerReadAreExplained() {
        String stock = "{'metrics':['stock_qty'],'time':{'range':{'relative':'last_week'}}}";
        DashboardRecord r = service.create(SUPPLY, "库存", null);
        r = service.save(SUPPLY, r.id(), r.version(), spec("库存", fx.widget("w1", "kpi", stock)));
        r = service.publish(SUPPLY, r.id(), r.version());
        // sam 之后被移出供应链分析角色。
        Scope moved =
                new Scope(
                        SUPPLY.tenant(),
                        "w",
                        SUPPLY.userId(),
                        Set.of("analyst"),
                        SUPPLY.attributes(),
                        2);
        assertThat(service.version(moved, r.id(), 1).problems())
                .containsExactly("组件「上周期末库存」：你没有查看这个组件数据的权限");
    }

    @Test
    void onlyTheLatestVersionsAreKept() {
        DashboardRecord r = service.create(ALICE, "周报", null);
        for (int i = 1; i <= DashboardRules.MAX_VERSIONS + 2; i++) {
            r = publish(r, spec("第" + i + "次", fx.widget("w1", "kpi", GMV)));
        }
        String id = r.id();
        List<VersionSummary> versions = service.versions(ALICE, id);
        assertThat(versions).hasSize(DashboardRules.MAX_VERSIONS);
        assertThat(versions.getFirst().number()).isEqualTo(DashboardRules.MAX_VERSIONS + 2);
        assertThat(versions.getLast().number()).isEqualTo(3);
        assertThatThrownBy(() -> service.version(ALICE, id, 2)).hasMessageContaining("只保留最近 30 版");
    }

    @Test
    void deletingTheDashboardDropsItsHistory() {
        DashboardRecord r = twoVersions();
        service.delete(ALICE, r.id());
        assertThat(fx.store.history).isEmpty();
        assertThat(codeOf(() -> service.versions(ALICE, r.id()))).isEqualTo(ErrorCode.NOT_FOUND);
    }
}
