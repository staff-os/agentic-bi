package io.staffos.analysis;

import static io.staffos.analysis.AnalysisFixture.ADA;
import static io.staffos.analysis.AnalysisFixture.ALICE;
import static io.staffos.analysis.AnalysisFixture.BOB;
import static io.staffos.analysis.AnalysisFixture.GUEST;
import static io.staffos.analysis.AnalysisFixture.SAM;
import static io.staffos.analysis.AnalysisFixture.gmvBy;
import static io.staffos.analysis.AnalysisFixture.lastWeek;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.analysis.AnalysisFields.FieldPanel;
import io.staffos.analysis.AnalysisFields.PanelDimension;
import io.staffos.analysis.AnalysisFields.PanelMetric;
import io.staffos.analysis.AnalysisLayout.LayoutCondition;
import io.staffos.analysis.AnalysisLayout.LayoutFilter;
import io.staffos.analysis.AnalysisLayout.LayoutTime;
import io.staffos.analysis.AnalysisService.AnalysisRun;
import io.staffos.analysis.AnalysisService.AnalysisSummary;
import io.staffos.analysis.AnalysisService.OpenedAnalysis;
import io.staffos.analysis.AnalysisService.SaveAnalysis;
import io.staffos.common.BiException;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.service.DependentAssetProvider.AssetUse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AnalysisServiceTest {
    private final AnalysisFixture f = new AnalysisFixture();
    private final AnalysisService service = f.service;

    private static List<Object> column(AnalysisRun run, String name) {
        return run.result().rows().stream().map(r -> r.get(name)).toList();
    }

    @Test
    void theFieldPanelShowsWhatTheViewerMaySeeAndWhereEachFieldLives() {
        FieldPanel alice = service.fields(ALICE);
        assertThat(alice.metrics())
                .extracting(PanelMetric::key)
                .contains("gmv", "pay_cvr")
                .doesNotContain("stock_qty");
        assertThat(alice.dimensions()).extracting(PanelDimension::key).doesNotContain("category");
        assertThat(alice.datasets()).extracting(d -> d.key()).containsExactly("ds_trade");
        assertThat(alice.grains()).containsExactly("day", "week", "month", "quarter", "year");

        PanelMetric gmv =
                alice.metrics().stream()
                        .filter(m -> m.key().equals("gmv"))
                        .findFirst()
                        .orElseThrow();
        assertThat(gmv.additive()).isTrue();
        assertThat(gmv.type()).isEqualTo("atomic");
        assertThat(gmv.domainName()).isEqualTo("交易");
        assertThat(gmv.datasets()).containsExactly("ds_trade");
        PanelMetric cvr =
                alice.metrics().stream()
                        .filter(m -> m.key().equals("pay_cvr"))
                        .findFirst()
                        .orElseThrow();
        assertThat(cvr.additive()).as("a ratio does not add up").isFalse();

        FieldPanel ada = service.fields(ADA);
        PanelDimension area =
                ada.dimensions().stream()
                        .filter(d -> d.key().equals("area"))
                        .findFirst()
                        .orElseThrow();
        assertThat(area.datasets()).containsExactlyInAnyOrder("ds_trade", "ds_inventory");
        assertThat(area.child()).isEqualTo("province");
        PanelDimension province =
                ada.dimensions().stream()
                        .filter(d -> d.key().equals("province"))
                        .findFirst()
                        .orElseThrow();
        assertThat(province.parent()).isEqualTo("area");
        assertThat(province.child()).isNull();
    }

    @Test
    void runningALayoutGivesTheViewersOwnRows() {
        AnalysisRun sam = service.run(gmvBy("area"), SAM);
        assertThat(column(sam, "area")).containsExactlyInAnyOrder("华东", "华南", "华北");
        assertThat(sam.query().metrics()).extracting(m -> m.metric()).containsExactly("gmv");
        assertThat(sam.result().lineage().calibers()).containsExactly("gmv@v2");

        AnalysisRun alice = service.run(gmvBy("area"), ALICE);
        assertThat(column(alice, "area")).containsExactly("华东");
        assertThat(column(alice, "gmv"))
                .isEqualTo(
                        sam.result().rows().stream()
                                .filter(r -> "华东".equals(r.get("area")))
                                .map(r -> r.get("gmv"))
                                .toList());
    }

    @Test
    void filtersConditionsTotalsAndTimeAllReachTheEngine() {
        AnalysisLayout byChannel = gmvBy("channel");
        AnalysisRun all = service.run(byChannel, SAM);
        AnalysisRun live =
                service.run(
                        byChannel.with(
                                List.of("gmv"),
                                List.of("channel"),
                                null,
                                List.of(new LayoutFilter("channel", "in", List.of("直播"))),
                                List.of(),
                                null),
                        SAM);
        assertThat(column(live, "channel")).containsExactly("直播");

        double smallest =
                all.result().rows().stream()
                        .mapToDouble(r -> ((Number) r.get("gmv")).doubleValue())
                        .min()
                        .orElseThrow();
        AnalysisRun big =
                service.run(
                        byChannel.with(
                                List.of("gmv"),
                                List.of("channel"),
                                null,
                                List.of(),
                                List.of(new LayoutCondition("gmv", "gt", List.of(smallest))),
                                null),
                        SAM);
        assertThat(big.result().rows()).hasSize(all.result().rows().size() - 1);

        AnalysisLayout total =
                new AnalysisLayout(
                        null,
                        List.of("gmv"),
                        List.of("area"),
                        null,
                        lastWeek(),
                        List.of(),
                        List.of(),
                        null,
                        100,
                        true,
                        "table",
                        java.util.List.of());
        assertThat(service.run(total, SAM).result().total()).isNotNull();

        AnalysisLayout weekly =
                new AnalysisLayout(
                        null,
                        List.of("gmv"),
                        List.of(),
                        null,
                        new LayoutTime("week", TimeRange.relative("last_n_weeks", 8), null),
                        List.of(),
                        List.of(),
                        null,
                        100,
                        false,
                        "line",
                        java.util.List.of());
        AnalysisRun weeks = service.run(weekly, SAM);
        assertThat(weeks.result().rows()).hasSize(8);
        assertThat(weeks.result().rows().get(0).get("period").toString())
                .isLessThan(weeks.result().rows().get(7).get("period").toString());

        AnalysisLayout yoy =
                new AnalysisLayout(
                        null,
                        List.of("gmv"),
                        List.of("area"),
                        null,
                        new LayoutTime(null, TimeRange.relative("last_week", null), "wow"),
                        List.of(),
                        List.of(),
                        null,
                        100,
                        false,
                        "table",
                        java.util.List.of());
        assertThat(service.run(yoy, SAM).result().rows().get(0)).containsKey("gmv_wow");
        AnalysisLayout rolling =
                new AnalysisLayout(
                        null,
                        List.of("gmv"),
                        List.of("area"),
                        null,
                        new LayoutTime(null, TimeRange.relative("last_n_days", 30), "pop"),
                        List.of(),
                        List.of(),
                        null,
                        100,
                        false,
                        "table",
                        java.util.List.of());
        assertThat(service.run(rolling, SAM).result().rows().get(0))
                .containsKeys("gmv_pop", "gmv_pop_prev");

        AnalysisLayout pivot =
                new AnalysisLayout(
                        null,
                        List.of("gmv"),
                        List.of("area"),
                        "channel",
                        lastWeek(),
                        List.of(),
                        List.of(),
                        null,
                        100,
                        false,
                        "pivot",
                        java.util.List.of());
        assertThat(service.run(pivot, SAM).result().rows()).hasSize(3 * 4);
    }

    @Test
    void removingTrendGrainDoesNotChangeAutomaticPeriodForFixedCalculations() {
        var input =
                new AnalysisLayout(
                        null,
                        List.of("gmv"),
                        List.of(),
                        null,
                        new LayoutTime("week", null, null),
                        List.of(),
                        List.of(),
                        null,
                        100,
                        false,
                        "table",
                        List.of(
                                new AnalysisLayout.Calculation(
                                        "八周合计", "gmv", "fixed", List.of(), null)));
        var run = service.run(input, SAM);
        assertThat(run.result().rows()).hasSize(8);
        double expected =
                column(run, "gmv").stream().mapToDouble(x -> ((Number) x).doubleValue()).sum();
        for (Object v : column(run, "calc_2")) {
            assertThat(((Number) v).doubleValue())
                    .isCloseTo(expected, org.assertj.core.api.Assertions.within(0.01));
        }
    }

    @Test
    void anInvalidLayoutIsRejectedBeforeAnyQuery() {
        assertThatThrownBy(() -> service.run(gmvBy("category"), ADA))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("没有「品类」");
    }

    @Test
    void anAnswersQueryOpensTrimmedToTheViewer() {
        SemanticQuery q =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(
                                SemanticQuery.MetricRef.of("gmv"),
                                SemanticQuery.MetricRef.of("stock_qty")),
                        List.of(),
                        List.of(SemanticQuery.DimensionRef.of("area")),
                        FilterNode.leaf("area", "eq", "华东"),
                        null,
                        new TimeSpec(
                                null,
                                null,
                                TimeRange.relative("last_week", null),
                                List.of(),
                                null,
                                null),
                        List.of(),
                        null,
                        null);
        LayoutQueries.FromQuery out = service.fromQuery(q, ALICE);
        assertThat(out.layout().metrics()).containsExactly("gmv");
        assertThat(out.layout().filters())
                .containsExactly(new LayoutFilter("area", "in", List.of("华东")));
        assertThat(out.dropped()).containsExactly("指标「stock_qty」");
    }

    @Test
    void openingAnAnswerNamesTheCalculationsLeftOut() {
        SemanticQuery q =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(SemanticQuery.MetricRef.of("gmv")),
                        List.of(
                                new SemanticQuery.Derived("r", "ratio(gmv, gmv)"),
                                new SemanticQuery.Derived("s", "falls(gmv, 2)"),
                                new SemanticQuery.Derived("d", "delta(gmv)")),
                        List.of(SemanticQuery.DimensionRef.of("area")),
                        null,
                        null,
                        new TimeSpec(
                                null,
                                null,
                                TimeRange.relative("last_week", null),
                                List.of(),
                                null,
                                null),
                        List.of(),
                        null,
                        new SemanticQuery.Options("detail", null, "prefer", null));
        assertThat(service.fromQuery(q, ALICE).dropped())
                .containsExactly("派生计算（两个指标的比例、连续变化、变化量）", "逐条记录的明细（分析台显示汇总）");
    }

    @Test
    void filterValuesFollowTheRowPolicy() {
        assertThat(service.values("area", ALICE)).containsExactly("华东");
        assertThat(service.values("area", ADA)).contains("华东", "华南", "华北");
        assertThat(service.values("channel", ALICE)).contains("直播", "搜索");
        assertThatThrownBy(() -> service.values("category", ALICE)).hasMessageContaining("维度不存在");
    }

    private OpenedAnalysis save(String title, boolean shared) {
        return service.create(ALICE, new SaveAnalysis(title, "周会用", gmvBy("area"), shared, null));
    }

    @Test
    void savedAnalysesAreListedOpenedAndSharedWithTheTenant() {
        OpenedAnalysis mine = save("各大区GMV", false);
        assertThat(mine.editable()).isTrue();
        assertThat(mine.dropped()).isEmpty();
        assertThat(service.list(ALICE, false))
                .extracting(AnalysisSummary::title)
                .containsExactly("各大区GMV");
        assertThat(service.list(BOB, true)).isEmpty();
        assertThatThrownBy(() -> service.open(mine.id(), BOB)).hasMessageContaining("没有共享给你");

        OpenedAnalysis shared = service.share(ALICE, mine.id(), true);
        assertThat(shared.shared()).isTrue();
        List<AnalysisSummary> forBob = service.list(BOB, true);
        assertThat(forBob).extracting(AnalysisSummary::owner).containsExactly("alice");
        assertThat(forBob.get(0).mine()).isFalse();

        OpenedAnalysis bobs = service.open(mine.id(), BOB);
        assertThat(bobs.editable()).isFalse();
        assertThat(column(service.run(bobs.layout(), BOB), "area"))
                .as("bob's own region")
                .containsExactly("华南");
        assertThatThrownBy(() ->
                        service.update(
                                BOB,
                                mine.id(),
                                new SaveAnalysis("x", "", gmvBy(), false, bobs.updatedAt())))
                .hasMessageContaining("另存为");
        assertThatThrownBy(() -> service.delete(BOB, mine.id())).hasMessageContaining("只有创建人");

        OpenedAnalysis copy =
                service.create(BOB, new SaveAnalysis("各大区GMV", "", bobs.layout(), false, null));
        assertThat(copy.owner()).isEqualTo("bob");
        assertThat(service.list(BOB, false)).hasSize(1);

        service.delete(ADA, copy.id());
        assertThat(service.list(BOB, false)).isEmpty();
    }

    @Test
    void savingChecksTitleRightsAndConcurrentChanges() {
        assertThatThrownBy(() ->
                        service.create(GUEST, new SaveAnalysis("x", "", gmvBy(), false, null)))
                .hasMessageContaining("查看者不能保存");
        assertThatThrownBy(() -> save(" ", false)).hasMessageContaining("请填写标题");
        assertThatThrownBy(() -> save("长".repeat(61), false)).hasMessageContaining("最多 60 个字");
        assertThatThrownBy(() ->
                        service.create(
                                ALICE,
                                new SaveAnalysis("x", "长".repeat(501), gmvBy(), false, null)))
                .hasMessageContaining("说明最多");
        OpenedAnalysis a = save("A", false);
        assertThatThrownBy(() -> save("A", false)).hasMessageContaining("已经有一个叫「A」");
        assertThatThrownBy(() ->
                        service.create(
                                ALICE, new SaveAnalysis("B", "", gmvBy("category"), false, null)))
                .hasMessageContaining("维度「category」");

        OpenedAnalysis renamed =
                service.update(
                        ALICE,
                        a.id(),
                        new SaveAnalysis("A2", "新说明", gmvBy("channel"), true, a.updatedAt()));
        assertThat(renamed.title()).isEqualTo("A2");
        assertThat(renamed.shared()).isTrue();
        assertThat(renamed.layout().rows()).containsExactly("channel");
        assertThatThrownBy(() ->
                        service.update(
                                ALICE,
                                a.id(),
                                new SaveAnalysis("A3", "", gmvBy(), false, a.updatedAt())))
                .hasMessageContaining("刚被修改过");
        assertThatThrownBy(() ->
                        service.update(
                                ALICE, a.id(), new SaveAnalysis("A3", "", gmvBy(), false, null)))
                .hasMessageContaining("updatedAt");
        service.update(
                ALICE, a.id(), new SaveAnalysis("A2", "", gmvBy(), false, renamed.updatedAt()));
    }

    @Test
    void eachPersonKeepsAtMostAHundred() {
        for (int i = 0; i < AnalysisService.MAX_PER_OWNER; i++) {
            Instant at = Instant.parse("2026-12-01T00:00:00Z").plusSeconds(i);
            f.store.insert(
                    new AnalysisRecord(
                            "an" + i, "default", "alice", "t" + i, "", gmvBy(), false, at, at));
        }
        assertThatThrownBy(() -> save("one more", false)).hasMessageContaining("最多保存 100 个");
    }

    @Test
    void savedAnalysesTakePartInMetricImpact() {
        OpenedAnalysis a = save("GMV 分析", true);
        save("私有", false);
        assertThat(service.assetsUsing("gmv", "default"))
                .containsExactly("分析：GMV 分析（" + a.id() + "）");
        assertThat(service.usesOf("gmv"))
                .extracting(AssetUse::kind, AssetUse::owner, AssetUse::shared)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("analysis", "alice", true),
                        org.assertj.core.groups.Tuple.tuple("analysis", "alice", false));
        assertThat(service.usesOf("order_cnt")).isEmpty();
    }

    @Test
    void openingASavedAnalysisTrimsWhatTheViewerLost() {
        Instant at = Instant.parse("2026-12-01T00:00:00Z");
        AnalysisLayout withStock =
                new AnalysisLayout(
                        null,
                        List.of("gmv", "stock_qty"),
                        List.of("area"),
                        null,
                        lastWeek(),
                        List.of(),
                        List.of(),
                        null,
                        100,
                        false,
                        "auto",
                        java.util.List.of());
        f.store.insert(
                new AnalysisRecord(
                        "an-x", "default", "ada", "库存与GMV", "", withStock, true, at, at));
        OpenedAnalysis forAlice = service.open("an-x", ALICE);
        assertThat(forAlice.layout().metrics()).containsExactly("gmv");
        assertThat(forAlice.dropped()).containsExactly("指标「stock_qty」");
        assertThat(service.open("an-x", ADA).dropped()).isEmpty();
        assertThat(Map.of("k", forAlice.updatedAt())).containsValue(at);
    }
}
