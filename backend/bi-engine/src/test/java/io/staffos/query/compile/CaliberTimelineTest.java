package io.staffos.query.compile;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.TimePartitionBinding;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class CaliberTimelineTest {

  @Test
  void detectsCaliberSwitchBoundaryAndProducesChineseNotice() {
    SemanticModel base = DemoModel.load(LocalDate.of(2026, 12, 15));
    Metric gmv = base.metric("gmv").orElseThrow();
    MetricCaliber current = base.caliber(gmv.defaultCaliber()).orElseThrow();

    MetricCaliber v1 =
        new MetricCaliber(
            "gmv@v1",
            "gmv",
            1,
            current.dataset(),
            current.aggregation(),
            null,
            null,
            current.filters(),
            current.timeField(),
            current.additivity(),
            "旧口径（含取消单）",
            LocalDate.of(2026, 1, 1),
            LocalDate.of(2026, 5, 31),
            CaliberStatus.RETIRED,
            "sam",
            null);
    MetricCaliber v2 =
        new MetricCaliber(
            "gmv@v2",
            "gmv",
            2,
            current.dataset(),
            current.aggregation(),
            null,
            null,
            current.filters(),
            current.timeField(),
            current.additivity(),
            "新口径（剔除取消单）",
            LocalDate.of(2026, 6, 1),
            null,
            CaliberStatus.ACTIVE,
            "ada",
            null);
    SemanticModel model = base.toBuilder().putCaliber(v1).putCaliber(v2).build();

    var crossed =
        CaliberTimeline.analyze(model, "gmv", LocalDate.of(2026, 5, 1), LocalDate.of(2026, 7, 1));
    assertThat(crossed.crossedSwitchBoundary()).isTrue();
    assertThat(crossed.segments()).hasSize(2);
    assertThat(crossed.notice()).contains("2026-06-01").contains("gmv@v1 → gmv@v2");

    var single =
        CaliberTimeline.analyze(model, "gmv", LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 31));
    assertThat(single.crossedSwitchBoundary()).isFalse();
    assertThat(single.notice()).isEmpty();
  }

  @Test
  void resolvesTableFamilyIntoDirectTableOrBoundedUnionAll() {
    List<TimePartitionBinding> family =
        List.of(
            new TimePartitionBinding("dwd_trade_v1", null, LocalDate.of(2026, 5, 31), "v1"),
            new TimePartitionBinding("dwd_trade_v2", LocalDate.of(2026, 6, 1), null, "v2"));

    String single =
        CaliberTimeline.resolveTableFamilySource(
            family, "dt", LocalDate.of(2026, 6, 10), LocalDate.of(2026, 6, 20));
    assertThat(single).isEqualTo("dwd_trade_v2");

    String union =
        CaliberTimeline.resolveTableFamilySource(
            family, "dt", LocalDate.of(2026, 5, 15), LocalDate.of(2026, 6, 15));
    assertThat(union)
        .contains(
            "SELECT * FROM dwd_trade_v1 WHERE dt >= DATE '2026-05-15' AND dt <= DATE '2026-05-31'")
        .contains("UNION ALL")
        .contains(
            "SELECT * FROM dwd_trade_v2 WHERE dt >= DATE '2026-06-01' AND dt <= DATE '2026-06-15'");
  }
}
