package io.staffos.dashboard;

import static io.staffos.dashboard.DashboardFixture.ALICE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.analysis.LayoutQueries;
import io.staffos.common.BiException;
import io.staffos.dashboard.DashboardSpec.Filters;
import io.staffos.dashboard.DashboardSpec.Widget;
import java.util.List;
import org.junit.jupiter.api.Test;

class DashboardReuseTest {
    private static final DashboardFixture F = new DashboardFixture();
    private static final String PART =
            "{'metrics':[{'metric':'gmv','projection':{'operation':'subset','field':'channel','value':'推荐'}},'gmv'],'derived':[{'name':'fraction','expr':'ratio(projected_measure,"
                + " gmv)'}],'time':{'range':'last_week'}}";
    private static final String BASE = "{'metrics':['gmv'],'time':{'range':'last_week'}}";

    private static DashboardSpec board(Widget widget) {
        return new DashboardSpec("范围保护", "", Filters.NONE, List.of(widget));
    }

    @Test
    void saveRetainsSubsetOrRefusesOldClients() {
        var created = F.service.create(ALICE, "范围保护", null);
        var original = F.widget("w", "table", PART);
        var saved = F.service.save(ALICE, created.id(), created.version(), board(original));
        var w = saved.draft().widget("w").orElseThrow();
        assertThat(w.title()).contains("条件子集");
        var lost = F.widget("w", "table", BASE);
        assertThatThrownBy(() -> F.service.save(ALICE, saved.id(), saved.version(), board(lost)))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("只能调整标题和布局");
        var renamed =
                new Widget(
                        w.id(),
                        w.kind(),
                        "修改标题",
                        w.query(),
                        null,
                        w.layout(),
                        w.followTime(),
                        w.linkage());
        var next = F.service.save(ALICE, saved.id(), saved.version(), board(renamed));
        assertThat(next.draft().widget("w").orElseThrow().query()).isEqualTo(w.query());
        assertThat(next.draft().widget("w").orElseThrow().title()).isEqualTo("修改标题");
    }

    @Test
    void fixedAndAllRecordsCannotSilentlyBecomeLastWeek() {
        var model = F.semantics.current(ALICE);
        for (String range : List.of("{'start':'2026-12-01','end':'2026-12-05'}", "'all_records'")) {
            var original =
                    F.widget("w", "table", "{'metrics':['gmv'],'time':{'range':" + range + "}}");
            var saved = DashboardRules.normalize(original, model);
            assertThat(saved.followTime()).isFalse();
            assertThat(saved.query().time()).isEqualTo(original.query().time());
            assertThatThrownBy(() ->
                            DashboardRules.protectExisting(saved, F.widget("w", "table", BASE)))
                    .isInstanceOf(BiException.class);
        }
    }

    @Test
    void cannotOpenProjectionsAsBaseMetricInAnalysis() {
        assertThatThrownBy(() -> LayoutQueries.fromQuery(F.query(PART)))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("临时计算");
    }
}
