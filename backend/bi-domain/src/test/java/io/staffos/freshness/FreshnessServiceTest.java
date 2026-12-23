package io.staffos.freshness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.freshness.FreshnessService.DatasetFreshness;
import io.staffos.freshness.FreshnessService.Readiness;
import io.staffos.query.result.DataFreshness;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class FreshnessServiceTest {
  private static final LocalDate DEC14 = LocalDate.of(2026, 12, 14);
  private final FreshnessFixture f;

  FreshnessServiceTest() throws Exception {
    f = new FreshnessFixture();
  }

  @AfterEach
  void close() throws Exception {
    f.close();
  }

  private DatasetFreshness sales() {
    return f.service.get("default", "ds_sales");
  }

  @Test
  void unknownUntilProbedThenFresh() {
    assertThat(sales().status()).isEqualTo(FreshnessStatus.UNKNOWN);
    assertThat(sales().note()).isEqualTo("尚未检查数据更新");
    f.service.tick();
    DatasetFreshness s = sales();
    assertThat(s.status()).isEqualTo(FreshnessStatus.FRESH);
    assertThat(s.statusLabel()).isEqualTo("正常");
    assertThat(s.latest()).isEqualTo(DEC14);
    assertThat(s.expected()).isEqualTo(DEC14);
    assertThat(s.rule()).isEqualTo("T+1 06:00");
    assertThat(s.ruleText()).isEqualTo("每天 06:00 后应包含昨天的数据");
    assertThat(s.probeable()).isTrue();
    assertThat(s.note()).isNull();
    assertThat(s.checkedAt()).isEqualTo(f.clock.instant());
    assertThat(f.service.list("default"))
        .extracting(DatasetFreshness::dataset)
        .contains("ds_sales");
    // Nothing bumped yet: the hour stands in.
    assertThat(f.service.version("sales")).startsWith("h");
  }

  @Test
  void aStricterRuleMakesItLateUntilTheDataArrives() throws Exception {
    f.declare("T+0 00:00");
    f.service.check("default", "ds_sales");
    DatasetFreshness late = sales();
    assertThat(late.status()).isEqualTo(FreshnessStatus.LATE);
    assertThat(late.note()).isEqualTo("销售日汇总应于 12-15 00:00 前更新至 12-15，目前截至 12-14");
    Readiness r = f.service.ready(List.of("ds_sales", "missing"), null);
    assertThat(r.ready()).isFalse();
    assertThat(r.reason()).isEqualTo("销售日汇总 截至 12-14，应为 12-15");
    assertThat(r.latest()).isEqualTo(DEC14);
    assertThat(f.service.of("t1", List.of("ds_sales")))
        .singleElement()
        .satisfies(d -> assertThat(d.late()).isTrue());

    f.sql("INSERT INTO fct VALUES (DATE '2026-12-15', 'e', 3)");
    f.clock.now = f.clock.now.plusSeconds(60);
    f.service.tick();
    DatasetFreshness fresh = sales();
    assertThat(fresh.status()).isEqualTo(FreshnessStatus.FRESH);
    assertThat(fresh.changedAt()).isEqualTo(f.clock.instant());
    assertThat(f.service.version("sales")).isEqualTo("v1");
    assertThat(f.service.ready(List.of("ds_sales"), null).ready()).isTrue();
  }

  @Test
  void anAlertNeedsDataThroughTheEndOfItsPeriod() {
    f.declare("T+2 06:00");
    f.service.tick();
    assertThat(sales().status()).isEqualTo(FreshnessStatus.FRESH);
    Readiness notYet = f.service.ready(List.of("ds_sales"), LocalDate.of(2026, 12, 15));
    assertThat(notYet.ready()).isFalse();
    assertThat(notYet.reason()).isEqualTo("销售日汇总 截至 12-14，本次需要到 12-15");
    assertThat(f.service.ready(List.of("ds_sales"), DEC14).ready()).isTrue();
  }

  @Test
  void anUpdateNotificationInvalidatesCachesOnceWithinTheWindow() {
    f.service.tick();
    f.service.updated("default", "ds_sales");
    assertThat(f.service.version("sales")).isEqualTo("v1");
    assertThat(sales().notifiedAt()).isEqualTo(f.clock.instant());
    f.clock.now = f.clock.now.plusSeconds(5);
    f.service.updated("default", "ds_sales");
    assertThat(f.service.version("sales")).isEqualTo("v1");
    f.clock.now = f.clock.now.plus(FreshnessService.NOTIFY_WINDOW);
    f.service.updated("default", "ds_sales");
    assertThat(f.service.version("sales")).isEqualTo("v2");
    assertThat(sales().changedAt()).isEqualTo(f.clock.instant());
  }

  @Test
  void probesAgainOnlyAfterTheInterval() throws Exception {
    f.service.tick();
    var first = f.store.find("ds_sales").orElseThrow().attemptedAt();
    f.clock.now = f.clock.now.plus(Duration.ofMinutes(5));
    f.service.tick();
    assertThat(f.store.find("ds_sales").orElseThrow().attemptedAt()).isEqualTo(first);
    f.clock.now = f.clock.now.plus(Duration.ofMinutes(5));
    f.service.tick();
    assertThat(f.store.find("ds_sales").orElseThrow().attemptedAt()).isEqualTo(f.clock.instant());
  }

  @Test
  void repeatedFailuresMakeItUnknownButNeverBlockSends() throws Exception {
    f.service.tick();
    f.sql("DROP TABLE fct");
    for (int i = 0; i < 3; i++) {
      f.service.check("default", "ds_sales");
    }
    DatasetFreshness s = sales();
    assertThat(s.status()).isEqualTo(FreshnessStatus.UNKNOWN);
    assertThat(s.note()).startsWith("最近 3 次检查失败：");
    assertThat(s.latest()).isEqualTo(DEC14);
    assertThat(f.service.ready(List.of("ds_sales"), LocalDate.of(2026, 12, 20)).ready()).isTrue();
  }

  @Test
  void undeclaredDatasetsStillShowTheirLatestDate() {
    f.declare("");
    f.service.check("default", "ds_sales");
    DatasetFreshness s = sales();
    assertThat(s.status()).isEqualTo(FreshnessStatus.UNDECLARED);
    assertThat(s.latest()).isEqualTo(DEC14);
    assertThat(s.ruleText()).isNull();
    assertThat(s.expected()).isNull();
    assertThat(f.service.of("t1", List.of("ds_sales", "nope")))
        .extracting(DataFreshness::status)
        .containsExactly("UNDECLARED");
  }

  @Test
  void unknownDatasetsAreNotFound() {
    assertThatThrownBy(() -> f.service.get("default", "nope"))
        .isInstanceOfSatisfying(
            BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.NOT_FOUND));
  }
}
