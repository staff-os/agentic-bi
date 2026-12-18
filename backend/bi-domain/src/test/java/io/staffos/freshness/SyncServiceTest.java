package io.staffos.freshness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.freshness.SyncService.SyncScheduleView;
import java.time.LocalDate;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SyncServiceTest {
  private static final String T = FreshnessFixture.TENANT;
  private final FreshnessFixture f;

  SyncServiceTest() throws Exception {
    f = new FreshnessFixture();
  }

  @AfterEach
  void close() throws Exception {
    f.close();
  }

  @Test
  void aDailySyncReportsWhatItBreaks() throws Exception {
    assertThat(f.sync.schedule(T, "sales"))
        .returns(true, SyncScheduleView::available)
        .returns(false, SyncScheduleView::enabled)
        .returns("03:00", SyncScheduleView::time);
    SyncScheduleView on = f.sync.save(T, "sam", "sales", true, "03:00");
    assertThat(on.next())
        .isEqualTo(
            LocalDate.of(2026, 12, 16).atTime(3, 0).atZone(FreshnessFixture.ZONE).toInstant());
    assertThat(f.sync.tick()).isZero();

    f.sql("ALTER TABLE dim DROP COLUMN area");
    f.clock.at(LocalDate.of(2026, 12, 16), 3, 1);
    assertThat(f.sync.tick()).isEqualTo(1);
    SyncScheduleView ran = f.sync.schedule(T, "sales");
    assertThat(ran.lastOk()).isTrue();
    assertThat(ran.lastRun()).isEqualTo(f.clock.instant());
    assertThat(ran.lastResult()).isEqualTo("新增 0 张、删除 0 张、变更 1 张；影响 1 个已发布数据集");
    assertThat(f.notices).containsExactly("销售库/ds_sales: 表 dim 缺少列 area（字段 大区）");
    assertThat(f.sync.tick()).isZero();

    // The next day it runs again but the same dataset is not reported twice in a day.
    f.clock.at(LocalDate.of(2026, 12, 17), 3, 0);
    f.store.notices.add(T + "/ds_sales/2026-12-17");
    assertThat(f.sync.tick()).isEqualTo(1);
    assertThat(f.notices).hasSize(1);
  }

  @Test
  void missingTablesAndJoinColumnsAreReported() throws Exception {
    f.sql("ALTER TABLE fct DROP COLUMN region_code", "DROP TABLE dim");
    f.dataSources.sync(T, "sales");
    assertThat(SyncService.problems(FreshnessFixture.dataset(""), f.dataSources.tables(T, "sales")))
        .containsExactly("表 dim 不存在", "表 fct 缺少列 region_code（关联条件）");
  }

  @Test
  void aFailedOrRemovedSourceIsRecorded() throws Exception {
    f.sync.save(T, "sam", "sales", true, "04:30");
    f.sql("DROP ALL OBJECTS");
    f.clock.at(LocalDate.of(2026, 12, 16), 5, 0);
    f.sync.tick();
    // An empty database syncs fine; the dataset's tables are gone.
    assertThat(f.sync.schedule(T, "sales").lastResult()).contains("影响 1 个已发布数据集");
    f.dataSources.delete(T, "sales");
    f.clock.at(LocalDate.of(2026, 12, 17), 5, 0);
    f.sync.tick();
    assertThat(f.store.schedule(T, "sales").orElseThrow())
        .returns(false, SyncSchedule::lastOk)
        .returns("数据源不存在", SyncSchedule::lastResult);
  }

  @Test
  void builtInSourcesAndBadTimesAreRefused() {
    JdbcDataSource h2 = new JdbcDataSource();
    h2.setURL("jdbc:h2:mem:" + f.db + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
    h2.setUser("sa");
    h2.setPassword("pw");
    f.dataSources.registerBuiltIn(
        new DataSourceService.BuiltIn("wh", "内置", "", DataSourceType.H2, h2));
    assertThat(f.sync.schedule("*", "wh").available()).isFalse();
    assertThatThrownBy(() -> f.sync.save("*", "sam", "wh", true, "03:00"))
        .isInstanceOfSatisfying(
            BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.CONFLICT));
    assertThatThrownBy(() -> f.sync.save(T, "sam", "sales", true, "3 点"))
        .isInstanceOfSatisfying(
            BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_REQUEST));
    assertThat(f.sync.save(T, "sam", "sales", false, null))
        .returns("03:00", SyncScheduleView::time)
        .returns(null, SyncScheduleView::next);
  }
}
