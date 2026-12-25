package io.staffos.dashboard;

import static io.staffos.dashboard.DashboardFixture.ADMIN;
import static io.staffos.dashboard.DashboardFixture.ALICE;
import static io.staffos.dashboard.DashboardFixture.BOB;
import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.dashboard.DashboardRecord.Visibility;
import io.staffos.dashboard.DashboardService.WidgetData;
import io.staffos.dashboard.DashboardSpec.Filters;
import io.staffos.dashboard.DashboardSpec.Widget;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** 普通组件按自身行数上限展示和导出，不受问数 20 行预览限制，超过上限时才标记截断。 */
class DashboardRowsTest {
    private static final String DAILY =
            "{'metrics':['gmv'],'dimensions':['area','channel'],"
                    + "'time':{'range':{'relative':'last_n_days','n':%d},'grain':'day'}%s}";
    private static final String TREND =
            "{'metrics':['gmv'],'time':{'range':{'relative':'last_n_days','n':30},'grain':'day'}}";
    private static final String BY_PROVINCE_CHANNEL =
            "{'metrics':['gmv'],'dimensions':['province','channel'],"
                    + "'time':{'range':{'relative':'last_week'}},"
                    + "'order_by':[{'field':'gmv','desc':true}],'limit':100}";

    final DashboardFixture fx = new DashboardFixture();
    final DashboardService service = fx.service;

    private static String daily(int days, String more) {
        return DAILY.formatted(days, more);
    }

    private String published(Widget... widgets) {
        DashboardSpec spec =
                new DashboardSpec("明细看板", "", new Filters(null, List.of()), List.of(widgets));
        DashboardRecord r = service.create(ADMIN, "明细看板", null);
        r = service.save(ADMIN, r.id(), r.version(), spec);
        r = service.setVisibility(ADMIN, r.id(), Visibility.TENANT);
        return service.publish(ADMIN, r.id(), r.version()).id();
    }

    private WidgetData data(String id, String widget) {
        return service.data(ADMIN, id, widget, FilterState.NONE);
    }

    /** 导出工作簿中第 n 个工作表（从 1 起，1 为说明页）的行数，以及全部文本。 */
    private static long rows(Map<String, String> sheets, int n) {
        String xml = sheets.get("xl/worksheets/sheet" + n + ".xml");
        return Pattern.compile("<row[ >]").matcher(xml).results().count();
    }

    @Test
    void tablesAndChartsShowEveryRowUpToTheirOwnLimit() {
        String id =
                published(
                        fx.widget("table", "table", daily(7, "")),
                        fx.widget("line", "line", TREND),
                        fx.widget("bar", "bar", BY_PROVINCE_CHANNEL));
        for (String w : List.of("table", "line", "bar")) {
            var r = data(id, w).result();
            assertThat(r.rows()).as(w).hasSizeGreaterThan(20).hasSize(r.rowCount());
            assertThat(r.truncated()).as(w).isFalse();
        }
        // 折线图丢行时缺的是最近的日期。
        assertThat(data(id, "line").result().rows()).hasSize(30);
    }

    @Test
    void aTableOverItsLimitIsCutThereAndSaysSo() throws IOException {
        String id = published(fx.widget("w1", "table", daily(60, "")));
        var r = data(id, "w1").result();
        assertThat(r.rows()).hasSize(200);
        assertThat(r.rowCount()).isEqualTo(200);
        assertThat(r.truncated()).isTrue();
        assertThat(fx.queries.result(r.resultId(), ADMIN).rows()).hasSize(200);

        var sheets =
                DashboardEnhancementsTest.unzip(
                        service.export(ADMIN, id, FilterState.NONE, Map.of()).content());
        // 截断说明、表头和 200 行明细。
        assertThat(rows(sheets, 2)).isEqualTo(202);
        assertThat(String.join("", sheets.values())).contains("数据已截断，只包含前 200 行", "已截断");
    }

    @Test
    void reachingTheLimitExactlyIsNotTruncation() {
        int all = data(published(fx.widget("w1", "table", daily(3, ""))), "w1").result().rowCount();
        assertThat(all).isGreaterThan(20);
        var exact =
                data(published(fx.widget("w1", "table", daily(3, ",'limit':" + all))), "w1")
                        .result();
        assertThat(exact.rows()).hasSize(all);
        assertThat(exact.truncated()).isFalse();
        var less =
                data(published(fx.widget("w1", "table", daily(3, ",'limit':" + (all - 1)))), "w1")
                        .result();
        assertThat(less.rows()).hasSize(all - 1);
        assertThat(less.truncated()).isTrue();
    }

    @Test
    void theWorkbookHoldsTheRowsOnThePage() throws IOException {
        String id =
                published(fx.widget("w1", "table", daily(7, "")), fx.widget("w2", "line", TREND));
        int shown = data(id, "w1").result().rows().size();
        assertThat(shown).isGreaterThan(20);
        var sheets =
                DashboardEnhancementsTest.unzip(
                        service.export(ADMIN, id, FilterState.NONE, Map.of()).content());
        assertThat(rows(sheets, 2)).isEqualTo(shown + 1);
        assertThat(rows(sheets, 3)).isEqualTo(31);
        assertThat(String.join("", sheets.values())).doesNotContain("截断");
    }

    @Test
    void eachViewerKeepsTheirOwnRowsWithTheCacheOn() {
        String id = published(fx.widget("w1", "table", daily(14, "")));
        for (int round = 0; round < 2; round++) {
            var east = service.data(ALICE, id, "w1", FilterState.NONE).result();
            var south = service.data(BOB, id, "w1", FilterState.NONE).result();
            assertThat(east.rows())
                    .hasSizeGreaterThan(20)
                    .allMatch(r -> r.get("area").equals("华东"));
            assertThat(south.rows())
                    .hasSizeGreaterThan(20)
                    .allMatch(r -> r.get("area").equals("华南"));
            assertThat(east.cached()).isEqualTo(round > 0);
            assertThat(south.cached()).isEqualTo(round > 0);
        }
    }

    @Test
    void chatStillGetsTheShortPreviewOfTheSameQuery() {
        Widget w = fx.widget("w1", "table", daily(7, ",'limit':150"));
        var query = java.util.Objects.requireNonNull(w.query());
        String id = published(w);
        var page = data(id, "w1").result();
        var chat = fx.queries.execute(query, ADMIN);
        assertThat(chat.rows()).hasSize(20);
        assertThat(chat.rowCount()).isEqualTo(page.rowCount());
        // 反过来，问数缓存的预览也不会给看板使用。
        var other = fx.widget("w1", "table", daily(8, ",'limit':150"));
        assertThat(
                        fx.queries
                                .execute(java.util.Objects.requireNonNull(other.query()), ADMIN)
                                .rows())
                .hasSize(20);
        assertThat(data(published(other), "w1").result().rows()).hasSizeGreaterThan(20);
    }
}
