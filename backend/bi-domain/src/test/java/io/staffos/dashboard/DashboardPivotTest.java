package io.staffos.dashboard;

import static io.staffos.dashboard.DashboardFixture.ADMIN;
import static io.staffos.dashboard.DashboardFixture.ALICE;
import static io.staffos.dashboard.DashboardFixture.BOB;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.staffos.analysis.AnalysisCalculations;
import io.staffos.analysis.AnalysisCalculations.PivotSummary;
import io.staffos.analysis.AnalysisLayout.Calculation;
import io.staffos.common.BiException;
import io.staffos.common.mask.MaskPattern;
import io.staffos.dashboard.DashboardRecord.Visibility;
import io.staffos.dashboard.DashboardService.PivotData;
import io.staffos.dashboard.DashboardService.WidgetData;
import io.staffos.dashboard.DashboardSpec.DimensionFilter;
import io.staffos.dashboard.DashboardSpec.Filters;
import io.staffos.dashboard.DashboardSpec.Pivot;
import io.staffos.dashboard.DashboardSpec.TimeFilter;
import io.staffos.dashboard.DashboardSpec.Widget;
import io.staffos.query.acl.DatasetPolicies;
import io.staffos.query.acl.DatasetPolicy;
import io.staffos.query.acl.DatasetPolicy.ColumnMask;
import io.staffos.query.acl.DatasetPolicy.Targets;
import io.staffos.query.acl.DatasetPolicy.Unmatched;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.SemanticModel;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** 看板交叉表：小计按查看人权限重算，导出与页面的行列一致。 */
class DashboardPivotTest {
    private static final String QUERY =
            "{'metrics':['gmv','pay_cvr'],'dimensions':['area','province','channel'],"
                    + "'time':{'range':{'relative':'last_week'}},"
                    + "'order_by':[{'field':'gmv','desc':true}]}";
    private static final Pivot BY_CHANNEL = new Pivot("channel", true, false);

    final DashboardFixture fx = new DashboardFixture();

    private static Widget pivot(DashboardFixture fx, String query, Pivot p, Calculation... calcs) {
        Widget w = fx.widget("w1", "pivot", query);
        return new Widget(
                "w1",
                "pivot",
                "渠道交叉表",
                w.query(),
                null,
                w.layout(),
                true,
                true,
                List.of(calcs),
                p,
                null,
                null);
    }

    private static String published(DashboardFixture fx, Widget... widgets) {
        DashboardSpec spec =
                new DashboardSpec(
                        "交叉表看板",
                        "",
                        new Filters(
                                new TimeFilter(TimeRange.relative("last_week", null)),
                                List.of(new DimensionFilter("channel", List.of()))),
                        List.of(widgets));
        DashboardRecord r = fx.service.create(ADMIN, "交叉表看板", null);
        r = fx.service.save(ADMIN, r.id(), r.version(), spec);
        r = fx.service.setVisibility(ADMIN, r.id(), Visibility.TENANT);
        return fx.service.publish(ADMIN, r.id(), r.version()).id();
    }

    private static PivotData layout(WidgetData d) {
        return Objects.requireNonNull(d.pivot());
    }

    private static double number(Object v) {
        return ((Number) v).doubleValue();
    }

    private static List<Map<String, Object>> summary(WidgetData d, String... keys) {
        return layout(d).summaries().stream()
                .filter(s -> s.keys().equals(List.of(keys)))
                .map(PivotSummary::rows)
                .findFirst()
                .orElseThrow();
    }

    @Test
    void subtotalsAreComputedAgainForEachViewer() {
        String id = published(fx, pivot(fx, QUERY, BY_CHANNEL));
        WidgetData all = fx.service.data(ADMIN, id, "w1", FilterState.NONE);
        assertThat(layout(all).column()).isEqualTo("channel");
        assertThat(layout(all).rows()).containsExactly("area", "province");
        // 总计、总计×列、大区、大区×列、大区×省份。
        assertThat(layout(all).summaries()).hasSize(5);

        double sum = all.result().rows().stream().mapToDouble(r -> number(r.get("gmv"))).sum();
        Map<String, Object> total = summary(all).getFirst();
        assertThat(number(total.get("gmv"))).isCloseTo(sum, within(0.05));
        // 转化率不可加：合计等于单独查询的整体值，而不是各格之和或平均。
        var whole =
                fx.queries.execute(
                        fx.query(
                                "{'metrics':['pay_cvr'],'time':{'range':{'relative':'last_week'}}}"),
                        ADMIN);
        double cvr = number(whole.rows().getFirst().get("pay_cvr"));
        assertThat(number(total.get("pay_cvr"))).isCloseTo(cvr, within(1e-9));
        double average =
                all.result().rows().stream()
                        .mapToDouble(r -> number(r.get("pay_cvr")))
                        .average()
                        .orElseThrow();
        assertThat(cvr).isNotCloseTo(average, within(1e-9));

        WidgetData east = fx.service.data(ALICE, id, "w1", FilterState.NONE);
        WidgetData south = fx.service.data(BOB, id, "w1", FilterState.NONE);
        assertThat(summary(east, "area")).extracting(r -> r.get("area")).containsExactly("华东");
        assertThat(summary(south, "area")).extracting(r -> r.get("area")).containsExactly("华南");
        assertThat(number(summary(east).getFirst().get("gmv")))
                .isLessThan(number(total.get("gmv")))
                .isNotEqualTo(number(summary(south).getFirst().get("gmv")));
    }

    @Test
    void filtersApplyToSubtotals() {
        String id = published(fx, pivot(fx, QUERY, BY_CHANNEL));
        FilterState live =
                new FilterState(null, Map.of("channel", List.of("直播")), Map.of(), false, false);
        WidgetData d = fx.service.data(ADMIN, id, "w1", live);
        assertThat(summary(d, "area", "channel"))
                .isNotEmpty()
                .allMatch(r -> r.get("channel").equals("直播"));
        double sum = d.result().rows().stream().mapToDouble(r -> number(r.get("gmv"))).sum();
        assertThat(number(summary(d).getFirst().get("gmv"))).isCloseTo(sum, within(0.05));
    }

    @Test
    void theTableHasSubtotalLinesAndCanBeTurned() {
        String id = published(fx, pivot(fx, QUERY, BY_CHANNEL));
        WidgetData d = fx.service.data(ALICE, id, "w1", FilterState.NONE);
        PivotTable t = PivotTable.of(d.result(), layout(d));
        assertThat(t.corner()).isEqualTo("大区 / 省份");
        assertThat(t.headers()).contains("直播 · GMV", "合计 · GMV").doesNotHaveDuplicates();
        assertThat(t.lines()).allMatch(l -> l.values().size() == t.headers().size());
        var last = t.lines().getLast();
        var area = t.lines().get(t.lines().size() - 2);
        assertThat(last.label()).isEqualTo("合计");
        assertThat(area.label()).isEqualTo("华东 小计");
        // 只有一个大区时，小计与合计相同。
        assertThat(area.values()).isEqualTo(last.values());
        assertThat(t.lines()).filteredOn(PivotTable.Line::total).hasSize(2);

        PivotData turned = new PivotData("channel", layout(d).rows(), true, layout(d).summaries());
        PivotTable f = PivotTable.of(d.result(), turned);
        assertThat(f.corner()).isEqualTo("渠道");
        assertThat(f.headers()).contains("华东 小计 · GMV", "合计 · GMV");
        assertThat(f.lines()).hasSize(t.headers().size() / 2);
        assertThat(f.lines().getLast().values().getLast()).isEqualTo(last.values().getLast());
    }

    @Test
    void downloadsAndWorkbooksKeepTheLayout() throws IOException {
        String id = published(fx, pivot(fx, QUERY, BY_CHANNEL));
        WidgetData d = fx.service.data(ALICE, id, "w1", FilterState.NONE);
        PivotTable t = PivotTable.of(d.result(), layout(d));

        var stored = fx.queries.result(d.result().resultId(), ALICE).rows();
        assertThat(stored).hasSize(t.lines().size());
        assertThat(stored.getFirst().keySet()).containsExactlyElementsOf(headers(t));
        assertThat(stored.getLast()).containsEntry("大区 / 省份", "合计");

        var file = fx.service.export(ALICE, id, FilterState.NONE, Map.of());
        String sheet =
                DashboardEnhancementsTest.unzip(file.content()).get("xl/worksheets/sheet2.xml");
        assertThat(sheet).contains("大区 / 省份", "直播 · GMV", "华东 小计", "合计").doesNotContain("华南");
        Object total = t.lines().getLast().values().getLast();
        assertThat(sheet).contains("<v>" + total + "</v>");
    }

    private static List<String> headers(PivotTable t) {
        List<String> out = new java.util.ArrayList<>(List.of(t.corner()));
        out.addAll(t.headers());
        return out;
    }

    @Test
    void drillingMovesTheAxisThatWasClicked() {
        String rows = QUERY.replace("'province',", "");
        String id = published(fx, pivot(fx, rows, BY_CHANNEL));
        FilterState east = FilterState.NONE.withDrill(List.of(new DrillStep("area", "华东", null)));
        WidgetData d = fx.service.data(ADMIN, id, "w1", east);
        assertThat(layout(d).rows()).containsExactly("province");
        assertThat(layout(d).column()).isEqualTo("channel");

        String columns = published(fx, pivot(fx, rows, new Pivot("area", true, false)));
        WidgetData c = fx.service.data(ADMIN, columns, "w1", east);
        assertThat(layout(c).column()).isEqualTo("province");
        assertThat(layout(c).rows()).containsExactly("channel");
        assertThat(summary(c, "province")).isNotEmpty();
    }

    @Test
    void theDetailLimitDoesNotChangeTotals() {
        String few = QUERY.substring(0, QUERY.length() - 1) + ",'limit':3}";
        String id = published(fx, pivot(fx, few, BY_CHANNEL));
        String full = published(fx, pivot(fx, QUERY, BY_CHANNEL));
        WidgetData cut = fx.service.data(ADMIN, id, "w1", FilterState.NONE);
        assertThat(cut.result().rows()).hasSize(3);
        assertThat(cut.result().truncated()).isTrue();
        assertThat(summary(cut))
                .isEqualTo(summary(fx.service.data(ADMIN, full, "w1", FilterState.NONE)));
    }

    @Test
    void calculatedFieldsStayOutOfTotals() {
        String id =
                published(
                        fx,
                        pivot(
                                fx,
                                QUERY,
                                BY_CHANNEL,
                                new Calculation("占比", "gmv", "share", List.of(), null)));
        WidgetData d = fx.service.data(ADMIN, id, "w1", FilterState.NONE);
        PivotTable t = PivotTable.of(d.result(), layout(d));
        int share = t.headers().indexOf("合计 · 占比");
        assertThat(share).isPositive();
        assertThat(t.lines().getLast().values().get(share)).isNull();
        assertThat(t.lines().getFirst().values()).anyMatch(Objects::nonNull);
    }

    @Test
    void withoutTotalsAndWithoutRowsTheTableStillWorks() {
        String id = published(fx, pivot(fx, QUERY, new Pivot("channel", false, false)));
        WidgetData d = fx.service.data(ADMIN, id, "w1", FilterState.NONE);
        assertThat(layout(d).summaries()).isEmpty();
        PivotTable t = PivotTable.of(d.result(), layout(d));
        assertThat(t.lines()).noneMatch(PivotTable.Line::total);
        assertThat(t.headers()).noneMatch(h -> h.startsWith("合计"));

        String only = QUERY.replace("'area','province',", "");
        WidgetData one =
                fx.service.data(
                        ADMIN, published(fx, pivot(fx, only, BY_CHANNEL)), "w1", FilterState.NONE);
        PivotTable single = PivotTable.of(one.result(), layout(one));
        assertThat(single.lines())
                .singleElement()
                .extracting(PivotTable.Line::label)
                .isEqualTo("全部");
        assertThat(single.lines().getFirst().values()).doesNotContainNull();
    }

    @Test
    void hiddenGroupsCannotMergeSumsOrOverwriteFixedValuesInAnalysis() {
        DashboardFixture masked = maskedFixture();
        var query =
                masked.query(
                        "{'metrics':['gmv'],'dimensions':['channel'],'time':{'range':{'relative':'last_week'}}}");
        var fields =
                List.of(
                        new Calculation("分组金额", "gmv", "sum", List.of("channel"), null),
                        new Calculation("固定金额", "gmv", "fixed", List.of("channel"), null),
                        new Calculation("总金额", "gmv", "sum", List.of(), null));
        var result = new AnalysisCalculations(masked.queries, ALICE, query, fields).result();
        assertThat(result.rows()).hasSize(4);
        assertThat(result.columns())
                .extracting(c -> c.label())
                .contains("总金额")
                .doesNotContain("分组金额", "固定金额");
        assertThat(result.warnings())
                .anyMatch(v -> v.contains("脱敏") && v.contains("分组金额"))
                .anyMatch(v -> v.contains("脱敏") && v.contains("固定金额"));
        assertThat(masked.queries.result(result.resultId(), ALICE).rows())
                .allSatisfy(row ->
                        assertThat(row).containsKey("总金额").doesNotContainKeys("分组金额", "固定金额"));
        var visible = new AnalysisCalculations(masked.queries, ADMIN, query, fields).result();
        assertThat(visible.columns()).extracting(c -> c.label()).contains("总金额", "分组金额", "固定金额");
        assertThat(visible.rows())
                .allSatisfy(row -> {
                    assertThat(number(row.get("calc_2")))
                            .isCloseTo(number(row.get("gmv")), within(0.01));
                    assertThat(number(row.get("calc_3")))
                            .isCloseTo(number(row.get("gmv")), within(0.01));
                });
    }

    @Test
    void pivotAtPageLimitRetainsSummariesAndNeverExportsTheExtraRow() {
        var db = new JdbcTemplate(fx.h2);
        for (int count : List.of(999, 1000, 1001)) {
            var day = DashboardFixture.ANCHOR.plusDays(count - 998);
            db.update(
                    "INSERT INTO fct_trade_di SELECT ?, 'SH', 'C' || seq.num, 1, 0, 1, 1, 1, 0,"
                            + " null FROM SYSTEM_RANGE(1, ?) seq(num)",
                    day,
                    count);
            var query =
                    fx.query(
                            "{'metrics':['gmv'],'dimensions':['channel','area'],"
                                    + "'time':{'range':{'start':'"
                                    + day
                                    + "','end':'"
                                    + day
                                    + "'}},'limit':1000}");
            var calc = new AnalysisCalculations(fx.queries, ADMIN, query, List.of());
            var result = calc.result();
            assertThat(result.truncated()).as("实际分组数 %s", count).isEqualTo(count > 1000);
            assertThat(result.rows()).hasSize(Math.min(1000, count));
            assertThat(result.rowCount()).isEqualTo(result.rows().size());
            assertThat(fx.queries.result(result.resultId(), ADMIN).rows()).isEqualTo(result.rows());
            if (count > 1000) {
                assertThatThrownBy(() -> calc.pivot(List.of("channel"), "area"))
                        .isInstanceOf(BiException.class)
                        .hasMessageContaining("分组数量");
            } else {
                var summaries = calc.pivot(List.of("channel"), "area");
                assertThat(summaries.getLast().rows()).hasSize(count);
                assertThat(number(summaries.getFirst().rows().getFirst().get("gmv")))
                        .isEqualTo(count);
            }
        }
    }

    private static DashboardFixture maskedFixture() {
        DatasetPolicy policy =
                new DatasetPolicy(
                        false,
                        Unmatched.NONE,
                        Targets.NOBODY,
                        List.of(),
                        List.of(new ColumnMask("channel", MaskPattern.FULL)));
        DatasetPolicies policies =
                new DatasetPolicies() {
                    @Override
                    public Optional<DatasetPolicy> find(String tenant, String dataset) {
                        return dataset.equals("ds_trade") ? Optional.of(policy) : Optional.empty();
                    }

                    @Override
                    public long revision(String tenant) {
                        return 1;
                    }
                };
        return new DashboardFixture(policies, DashboardPivotTest::sensitiveChannel);
    }

    @Test
    void maskedDimensionsFallBackToTheDetailTable() {
        DashboardFixture masked = maskedFixture();
        String id = published(masked, pivot(masked, QUERY, BY_CHANNEL));
        WidgetData alice = masked.service.data(ALICE, id, "w1", FilterState.NONE);
        assertThat(alice.pivot()).isNull();
        assertThat(alice.notices()).containsExactly("「渠道」对你脱敏，不能排成交叉表，以下为明细表格");
        assertThat(alice.result().rows()).isNotEmpty();
        assertThat(masked.service.data(ADMIN, id, "w1", FilterState.NONE).pivot()).isNotNull();
    }

    @Test
    void restrictedDimensionsAreNotOfferedForDrilling() {
        // 既不能从脱敏的取值下钻，也不列出看不到的维度。
        DashboardFixture restricted =
                new DashboardFixture(DatasetPolicies.NONE, DashboardPivotTest::sensitiveChannel);
        String byArea =
                "{'metrics':['gmv'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}}}";
        String id = published(restricted, restricted.widget("w1", "bar", byArea));
        var alice = restricted.service.data(ALICE, id, "w1", FilterState.NONE).options();
        assertThat(alice.from()).containsExactly("area");
        assertThat(alice.to()).contains("province").doesNotContain("channel");
        assertThat(restricted.service.data(ADMIN, id, "w1", FilterState.NONE).options().to())
                .contains("channel");
        var step = new DrillStep("area", "华东", "channel");
        FilterState forced = FilterState.NONE.withDrill(List.of(step));
        assertThatThrownBy(() -> restricted.service.data(ALICE, id, "w1", forced))
                .isInstanceOf(BiException.class);
    }

    private static SemanticModel sensitiveChannel(SemanticModel m) {
        Dataset ds = m.dataset("ds_trade").orElseThrow();
        List<DatasetField> fields =
                ds.fields().stream()
                        .map(f ->
                                f.key().equals("channel")
                                        ? new DatasetField(
                                                f.key(),
                                                f.expr(),
                                                f.dataType(),
                                                f.semanticType(),
                                                2,
                                                f.dimension(),
                                                f.description())
                                        : f)
                        .toList();
        Dataset changed =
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
                        List.of());
        return m.toBuilder()
                .datasets(m.datasets().stream().map(d -> d == ds ? changed : d).toList())
                .build();
    }

    @Test
    void invalidCrosstabsAreRefusedWithAReason() {
        refused(fx.widget("w1", "pivot", QUERY), "需要选择列维度");
        refused(pivot(fx, QUERY, new Pivot("category", false, false)), "必须是组件已选的维度");
        refused(
                pivot(
                        fx,
                        QUERY.replace(
                                "'order_by'",
                                "'having':{'field':'gmv','op':'gt','value':1},'order_by'"),
                        BY_CHANNEL),
                "无法重新计算交叉表小计");
        refused(
                pivot(
                        fx,
                        QUERY.replace("'channel']", "{'dimension':'channel','alias':'渠道'}]"),
                        new Pivot("channel", false, false)),
                "不能使用别名或层级");
        Widget table = fx.widget("w1", "table", QUERY);
        refused(
                new Widget(
                        "w1",
                        "table",
                        "",
                        table.query(),
                        null,
                        null,
                        true,
                        true,
                        List.of(),
                        BY_CHANNEL,
                        null,
                        null),
                "只有交叉表组件");
    }

    private static void refused(Widget w, String reason) {
        assertThatThrownBy(() -> DashboardRules.validateWidget(w)).hasMessageContaining(reason);
    }

    @Test
    void theLayoutSurvivesStorage() {
        DashboardCodec codec = new DashboardCodec(fx.queries.parser());
        Widget w =
                DashboardRules.normalize(
                        pivot(fx, QUERY, new Pivot("channel", true, true)), fx.semantics.current());
        assertThat(Objects.requireNonNull(w.query()).limit()).isEqualTo(1000);
        assertThat(codec.widget(codec.widgetTree(w)).pivot()).isEqualTo(w.pivot());
        assertThat(w.withId("w9").pivot()).isEqualTo(w.pivot());
        assertThat(codec.widgetTree(fx.widget("w1", "table", QUERY)).has("pivot")).isFalse();
    }
}
