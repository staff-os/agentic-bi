package io.staffos.freshness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.query.compile.CaliberTimeline.BaseSource;
import io.staffos.query.compile.Dialect;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.SemanticType;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FreshnessProbeTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate D = LocalDate.of(2026, 12, 14);

    private static Optional<String> sql(Dataset ds) {
        return FreshnessProbe.sql(ds, Dialect.H2).map(BaseSource::text);
    }

    @Test
    void probesTheTimeFieldOnTheBaseTable() {
        Dataset ds = FreshnessFixture.dataset("T+1 06:00");
        assertThat(sql(ds)).contains("SELECT MAX(f.dt) AS latest FROM fct f");
    }

    @Test
    void readsEverySegmentOfASplitTable() {
        BaseSource s =
                FreshnessProbe.sql(FreshnessFixture.segmented("fct_old"), Dialect.H2).orElseThrow();
        assertThat(s.text())
                .contains("FROM fct_old", "UNION ALL", "FROM fct")
                .doesNotContain("amount");
        assertThat(s.params()).contains(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 1));
    }

    @Test
    void skipsDatasetsWithoutAProbeableTimeField() {
        Dataset ds = FreshnessFixture.dataset("T+1 06:00");
        assertThat(sql(withTime(ds, ""))).isEmpty();
        assertThat(sql(withTime(ds, "nope"))).isEmpty();
        // A time field on a joined table is not probed.
        assertThat(sql(withTime(ds, "area"))).isEmpty();
    }

    @Test
    void readsDatesFromAnyTemporalOrTextValue() {
        Instant noonUtc = D.atTime(12, 0).toInstant(ZoneOffset.UTC);
        assertThat(FreshnessProbe.toDate(null, ZONE)).isNull();
        assertThat(FreshnessProbe.toDate(D, ZONE)).isEqualTo(D);
        assertThat(FreshnessProbe.toDate(java.sql.Date.valueOf(D), ZONE)).isEqualTo(D);
        assertThat(FreshnessProbe.toDate(java.sql.Timestamp.from(noonUtc), ZONE)).isEqualTo(D);
        assertThat(FreshnessProbe.toDate(D.atTime(23, 0), ZONE)).isEqualTo(D);
        assertThat(FreshnessProbe.toDate(OffsetDateTime.of(D.atTime(18, 0), ZoneOffset.UTC), ZONE))
                .isEqualTo(D.plusDays(1));
        assertThat(FreshnessProbe.toDate(D.atTime(1, 0).atZone(ZONE), ZONE)).isEqualTo(D);
        assertThat(FreshnessProbe.toDate(noonUtc, ZONE)).isEqualTo(D);
        assertThat(FreshnessProbe.toDate(java.util.Date.from(noonUtc), ZONE)).isEqualTo(D);
        assertThat(FreshnessProbe.toDate(20261214, ZONE)).isEqualTo(D);
        assertThat(FreshnessProbe.toDate("2026-12-14 08:00:00", ZONE)).isEqualTo(D);
        assertThat(FreshnessProbe.toDate(LocalDateTime.of(2026, 12, 14, 0, 0), ZONE)).isEqualTo(D);
        assertThatThrownBy(() -> FreshnessProbe.toDate("soon", ZONE)).hasMessageContaining("不是日期");
    }

    @Test
    void aPartitionColumnReplacesTheTimeField() {
        assertThat(sql(FreshnessFixture.dataset("T+1 06:00 @part_day")))
                .contains("SELECT MAX(f.part_day) AS latest FROM fct f");
        assertThat(FreshnessProbe.toDate("2026121423", ZONE)).isEqualTo(D);
    }

    @Test
    void readsHoursFromTimesAndHourlyPartitions() {
        LocalDateTime nine = D.atTime(9, 0);
        assertThat(FreshnessProbe.toHour(null, ZONE)).isNull();
        assertThat(FreshnessProbe.toHour(D.atTime(9, 45), ZONE)).isEqualTo(nine);
        assertThat(FreshnessProbe.toHour("2026-12-14T09:45", ZONE)).isEqualTo(nine);
        assertThat(FreshnessProbe.toHour("2026-12-14 09:45:10.5", ZONE)).isEqualTo(nine);
        assertThat(FreshnessProbe.toHour("2026-12-14 09", ZONE)).isEqualTo(nine);
        assertThat(FreshnessProbe.toHour(2026121409, ZONE)).isEqualTo(nine);
        assertThat(FreshnessProbe.toHour("20261214094510", ZONE)).isEqualTo(nine);
        assertThat(FreshnessProbe.toHour(D.atTime(1, 0).toInstant(ZoneOffset.UTC), ZONE))
                .isEqualTo(nine);
        assertThatThrownBy(() -> FreshnessProbe.toHour("2026-12-14", ZONE))
                .hasMessageContaining("没有精确到小时");
        assertThatThrownBy(() -> FreshnessProbe.toHour(20261214, ZONE))
                .hasMessageContaining("没有精确到小时");
        assertThatThrownBy(() -> FreshnessProbe.toHour("2026121499", ZONE))
                .hasMessageContaining("不是时间");
    }

    private static Dataset withTime(Dataset ds, String timeField) {
        List<DatasetField> fields = new ArrayList<>(ds.fields());
        fields.add(new DatasetField("nope_x", "f.x", "date", SemanticType.TIME, 0, null, ""));
        return new Dataset(
                ds.key(),
                ds.name(),
                ds.domain(),
                ds.type(),
                ds.grain(),
                ds.dataSource(),
                ds.baseTable(),
                ds.baseAlias(),
                ds.joins(),
                timeField,
                ds.freshnessSla(),
                fields,
                ds.baseSql(),
                null,
                List.of());
    }
}
