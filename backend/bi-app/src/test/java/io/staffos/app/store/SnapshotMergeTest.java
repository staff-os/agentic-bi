package io.staffos.app.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.app.config.EnterpriseProperties.Merge;
import io.staffos.app.config.EnterpriseProperties.Source;
import io.staffos.app.store.FileSources.Sheet;
import io.staffos.datasource.DataSourceType;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 按主键合并变化数据，以及全量核对时的修正行数。 */
class SnapshotMergeTest {
    private static final LocalDateTime NOW = LocalDateTime.parse("2026-12-15T10:00:00");
    private final SnapshotMerge merge =
            new SnapshotMerge(
                    new Merge(List.of("ID"), "updated", null, "since", Duration.ofHours(1), null));

    @Test
    void changesReplaceRowsInPlaceAndNewRowsFollow() {
        var old = sheet("1,a,2026-12-01 08:00:00", "2,b,2026-12-02 08:00:00");
        var result =
                merge.changes(
                        old,
                        sheet(
                                "3,c,2026-12-03 08:00:00",
                                "1,x,2026-12-03 09:00:00",
                                "2,b,2026-12-02 08:00:00"));
        assertThat(result.sheet().rows())
                .extracting(row -> row.get(0) + row.get(1))
                .containsExactly("1x", "2b", "3c");
        assertThat(result.changed()).isEqualTo(2);
        assertThat(merge.changes(old, FileSources.EMPTY).sheet()).isSameAs(old);
        // 迟到的旧版本不覆盖较新的数据
        var late = merge.changes(old, sheet("2,old,2026-12-01 07:00:00"));
        assertThat(late.changed()).isZero();
    }

    @Test
    void theStartingPointIgnoresPlaceholderDates() {
        var old = sheet("1,a,2026-12-02 08:30:00", "2,b,", "3,c,9999-12-31 00:00:00");
        assertThat(merge.since(old, NOW)).isEqualTo("2026-12-02T07:30:00");
        assertThat(merge.since(sheet("3,c,9999-12-31 00:00:00"), NOW)).isNull();
    }

    @Test
    void aFullCheckCountsWhatIncrementsMissed() {
        var old =
                sheet(
                        "1,a,2026-12-01 08:00:00",
                        "2,deleted,2026-12-01 08:00:00",
                        "3,c,2026-12-01 08:00:00",
                        "4,d,2026-12-10 08:00:00");
        var next =
                sheet(
                        "5,new,2026-12-14 08:00:00",
                        "4,d,2026-12-10 08:00:00",
                        "3,silent,2026-12-01 08:00:00",
                        "1,a,2026-12-01 08:00:00");
        var result = merge.full(old, next, merge.since(old, NOW));
        // 删除和没有更新时间的修改是增量漏掉的，新增的一行属于正常变化
        assertThat(result.changed()).isEqualTo(3);
        assertThat(result.corrected()).isEqualTo(2);
        assertThat(result.sheet().rows())
                .extracting(List::getFirst)
                .containsExactly("1", "3", "4", "5");
    }

    @Test
    void keysMustIdentifyRows() {
        var old = sheet("1,a,2026-12-01 08:00:00");
        assertThatThrownBy(() -> merge.full(null, sheet("1,a,2026-12-01", "1,b,2026-12-01"), null))
                .hasMessageContaining("重复值");
        assertThatThrownBy(() -> merge.changes(old, sheet(",a,2026-12-01")))
                .hasMessageContaining("空值");
        // 分页时重复取到的同一行不算冲突
        assertThat(merge.full(null, sheet("1,a,2026-12-01", "1,a,2026-12-01"), null).sheet().rows())
                .hasSize(1);
        assertThatThrownBy(() -> merge.full(null, sheet("1,a,昨天"), null))
                .hasMessageContaining("日期或时间");
    }

    @Test
    void settingsAreCheckedAtStartup() {
        assertThatThrownBy(() -> new Merge(List.of(), "updated", null, "since", null, null))
                .hasMessageContaining("key");
        assertThatThrownBy(() -> new Merge(List.of("id"), "u", null, "s", null, Duration.ZERO))
                .hasMessageContaining("full");
        var noPlace = new Merge(List.of("id"), "u", "SELECT 1", null, null, null);
        assertThatThrownBy(() -> source(DataSourceType.HIVE, noPlace))
                .hasMessageContaining("{since}");
        assertThatThrownBy(() -> source(DataSourceType.API, noPlace)).hasMessageContaining("param");
    }

    private static Source source(DataSourceType type, Merge merge) {
        return new Source("t", "k", "订单", type, "", null, null, null, null, null, merge);
    }

    private static Sheet sheet(String... rows) {
        var all = new ArrayList<List<String>>();
        all.add(List.of("id", "name", "updated"));
        for (String row : rows) {
            all.add(List.of(row.split(",", -1)));
        }
        return FileSources.validated(all);
    }
}
