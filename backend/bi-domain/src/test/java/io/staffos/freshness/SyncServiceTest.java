package io.staffos.freshness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableChange;
import io.staffos.freshness.SyncService.SyncScheduleView;
import io.staffos.freshness.SyncService.SyncState;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.DatasetType;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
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

    /** On a shared source each tenant hears about its own datasets and sees no other's. */
    @Test
    void whatASyncBreaksIsShownToTheOwnerOnly() throws Exception {
        f.semantics.update(b -> b.own(SemanticModel.Owned.DATASET, "ds_sales", "other"));
        f.sql("ALTER TABLE dim DROP COLUMN area");
        var run = f.sync.start(T, "sam", "sales");
        assertThat(run.affected()).isEmpty();
        assertThat(run.message()).endsWith("影响 1 个已发布数据集（其中 1 个属于其他租户）");
        assertThat(f.notified).containsExactly("other");
        assertThat(f.service.list(T)).noneMatch(d -> d.dataset().equals("ds_sales"));
        assertThat(f.service.list("other")).anyMatch(d -> d.dataset().equals("ds_sales"));
    }

    @Test
    void aDailySyncReportsWhatItBreaks() throws Exception {
        assertThat(f.sync.schedule(T, "sales"))
                .returns(true, SyncScheduleView::available)
                .returns(false, SyncScheduleView::enabled)
                .returns("03:00", SyncScheduleView::time);
        SyncScheduleView on = f.sync.save(T, "sam", "sales", true, "03:00", SyncFrequency.DAILY);
        assertThat(on.next())
                .isEqualTo(
                        LocalDate.of(2026, 12, 16)
                                .atTime(3, 0)
                                .atZone(FreshnessFixture.ZONE)
                                .toInstant());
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
        assertThat(
                        SyncService.problems(
                                FreshnessFixture.dataset(""), f.dataSources.tables(T, "sales")))
                .containsExactly("表 dim 不存在", "表 fct 缺少列 region_code（关联条件）");
    }

    /** 分段底表中的每一张都要检查，不能只看主表。 */
    @Test
    void everySegmentTableIsChecked() throws Exception {
        f.sql(
                "CREATE TABLE fct_old AS SELECT * FROM fct",
                "ALTER TABLE fct_old DROP COLUMN amount");
        f.dataSources.sync(T, "sales");
        var tables = f.dataSources.tables(T, "sales");
        assertThat(SyncService.problems(FreshnessFixture.segmented("fct_old"), tables))
                .containsExactly("表 fct_old 缺少列 amount（字段 amount）");
        assertThat(SyncService.problems(FreshnessFixture.segmented("fct_gone"), tables))
                .containsExactly("表 fct_gone 不存在");
    }

    @Test
    void aFailedOrRemovedSourceIsRecorded() throws Exception {
        f.sync.save(T, "sam", "sales", true, "04:30", SyncFrequency.DAILY);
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
        assertThatThrownBy(() -> f.sync.save("*", "sam", "wh", true, "03:00", SyncFrequency.DAILY))
                .isInstanceOfSatisfying(
                        BiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.CONFLICT));
        assertThatThrownBy(() -> f.sync.save(T, "sam", "sales", true, "3 点", SyncFrequency.DAILY))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_REQUEST));
        assertThat(f.sync.save(T, "sam", "sales", false, null, SyncFrequency.DAILY))
                .returns("03:00", SyncScheduleView::time)
                .returns(null, SyncScheduleView::next);
    }

    private static Instant at(int day, int hour, int minute) {
        return LocalDate.of(2026, 12, day)
                .atTime(hour, minute)
                .atZone(FreshnessFixture.ZONE)
                .toInstant();
    }

    @Test
    void schedulesRunEveryFewHoursOrOnAWeekday() {
        // The clock stands at Tuesday 2026-12-15 10:00.
        var everySix = SyncFrequency.of(SyncFrequency.Unit.HOURLY, 6, null);
        assertThat(f.sync.save(T, "sam", "sales", true, "03:30", everySix))
                .returns(SyncFrequency.Unit.HOURLY, SyncScheduleView::frequency)
                .returns(at(15, 15, 30), SyncScheduleView::next);
        f.clock.at(LocalDate.of(2026, 12, 15), 15, 31);
        assertThat(f.sync.tick()).isEqualTo(1);
        assertThat(f.sync.tick()).isZero();
        assertThat(f.sync.schedule(T, "sales").next()).isEqualTo(at(15, 21, 30));

        var fridays = SyncFrequency.of(SyncFrequency.Unit.WEEKLY, null, 5);
        assertThat(f.sync.save(T, "sam", "sales", true, "03:30", fridays).next())
                .isEqualTo(at(18, 3, 30));
        f.clock.at(LocalDate.of(2026, 12, 18), 3, 30);
        assertThat(f.sync.tick()).isEqualTo(1);
        assertThat(f.sync.schedule(T, "sales").next()).isEqualTo(at(25, 3, 30));

        assertThatThrownBy(() -> SyncFrequency.of(SyncFrequency.Unit.HOURLY, 5, null))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> SyncFrequency.of(SyncFrequency.Unit.WEEKLY, null, 8))
                .isInstanceOf(BiException.class);
    }

    @Test
    void aSyncStartedByHandReportsWhatItBreaks() throws Exception {
        assertThat(f.sync.latest(T, "sales").state()).isEqualTo("IDLE");
        assertThat(f.sync.latestStates(T, null)).isEmpty();
        f.sql("ALTER TABLE dim DROP COLUMN area");
        var run = f.sync.start(T, "sam", "sales");
        assertThat(run.state()).isEqualTo("OK");
        assertThat(run.startedBy()).isEqualTo("sam");
        assertThat(run.message()).contains("变更 1 张", "影响 1 个已发布数据集");
        assertThat(run.affected())
                .singleElement()
                .returns("ds_sales", SyncRun.Affected::dataset)
                .returns(List.of("表 dim 缺少列 area（字段 大区）"), SyncRun.Affected::problems);
        assertThat(f.notices).hasSize(1);
        // Still broken: shown again, but the owner was already told today.
        assertThat(f.sync.start(T, "sam", "sales").affected()).hasSize(1);
        assertThat(f.notices).hasSize(1);
    }

    @Test
    void onlyOneSyncRunsAtATimeAndALostOneIsReplaced() {
        List<Runnable> waiting = new ArrayList<>();
        f.background = waiting::add;
        assertThat(f.sync.start(T, "sam", "sales").state()).isEqualTo("RUNNING");
        assertThat(f.sync.start(T, "ada", "sales").startedBy()).isEqualTo("sam");
        assertThat(f.sync.latestStates("other", null)).isEmpty();
        assertThat(f.sync.latestStates(T, "another")).isEmpty();
        assertThat(waiting).hasSize(1);
        f.sync.save(T, "sam", "sales", true, "10:05", SyncFrequency.DAILY);
        f.clock.at(FreshnessFixture.ANCHOR, 10, 6);
        // The schedule waits for the running sync instead of being skipped for the day.
        assertThat(f.sync.tick()).isZero();
        assertThat(f.sync.schedule(T, "sales").lastRun()).isNull();

        f.clock.at(FreshnessFixture.ANCHOR, 10, 30);
        assertThat(f.sync.latestStates(T, null)).containsEntry("sales", SyncState.RUNNING);
        f.clock.at(FreshnessFixture.ANCHOR, 10, 31);
        assertThat(f.sync.latestStates(T, null)).containsEntry("sales", SyncState.FAILED);
        assertThat(f.store.syncRun("sales").orElseThrow().state()).isEqualTo(SyncRun.State.RUNNING);
        assertThat(f.sync.latest(T, "sales"))
                .returns("FAILED", SyncService.SyncRunView::state)
                .returns("同步中断，请重新同步", SyncService.SyncRunView::message);
        assertThat(f.sync.tick()).isEqualTo(1);
        // The lost run comes back late and must not overwrite the newer outcome.
        waiting.getFirst().run();
        assertThat(f.sync.latestStates(T, "sales")).containsEntry("sales", SyncState.OK);
        assertThat(f.sync.latest(T, "sales"))
                .returns("OK", SyncService.SyncRunView::state)
                .returns(true, SyncService.SyncRunView::automatic);
    }

    @Test
    void aChangedTypeIsReportedOnceButALongerTextIsNot() throws Exception {
        f.sql("ALTER TABLE dim ALTER COLUMN area SET DATA TYPE VARCHAR(40)");
        assertThat(f.sync.start(T, "sam", "sales").affected()).isEmpty();
        f.sql("ALTER TABLE fct ALTER COLUMN amount SET DATA TYPE VARCHAR(40)");
        var run = f.sync.start(T, "sam", "sales");
        assertThat(run.affected())
                .singleElement()
                .satisfies(a ->
                        assertThat(a.problems())
                                .singleElement()
                                .asString()
                                .startsWith("表 fct 列 amount 的类型由 ")
                                .contains(" 变为 ")
                                .endsWith("（字段 amount）"));
        assertThat(f.notices).hasSize(1);
        var change = f.dataSources.get(T, "sales").lastSync().changes().getFirst();
        assertThat(change.table()).endsWith("fct");
        assertThat(change.columns())
                .singleElement()
                .returns("amount", TableChange.ColumnChange::name)
                .returns(TableChange.Kind.CHANGED, TableChange.ColumnChange::kind);
        assertThat(f.sync.start(T, "sam", "sales").affected()).isEmpty();
    }

    @Test
    void theQueryOfASqlDatasetIsChecked() throws Exception {
        f.publish(sqlDataset("SELECT dt, region_code AS region, amount FROM fct"));
        assertThat(f.sync.start(T, "sam", "sales").affected()).isEmpty();

        f.sql("ALTER TABLE fct ALTER COLUMN amount SET DATA TYPE VARCHAR(40)");
        assertThat(problems()).singleElement().asString().startsWith("自定义 SQL 引用的表 fct 列 amount");
        f.sql("ALTER TABLE fct DROP COLUMN region_code");
        assertThat(problems()).singleElement().asString().contains("自定义 SQL：SQL 无法执行，引用的列可能已删除或改名");
        f.sql("DROP TABLE fct");
        assertThat(problems()).singleElement().asString().contains("自定义 SQL：", "fct");

        f.sql("CREATE TABLE fct (dt DATE, amount VARCHAR(40))");
        f.publish(sqlDataset("SELECT * FROM fct"));
        assertThat(problems()).containsExactly("自定义 SQL 的结果缺少列 region（字段 大区）");
    }

    private List<String> problems() {
        return f.sync.start(T, "sam", "sales").affected().getFirst().problems();
    }

    private static Dataset sqlDataset(String sql) {
        return new Dataset(
                "ds_sales",
                "销售日汇总",
                "trade",
                DatasetType.STAR,
                "日",
                "sales",
                "",
                "f",
                List.of(),
                "dt",
                "",
                List.of(
                        new DatasetField("dt", "f.dt", "date", SemanticType.TIME, 0, null, "统计日期"),
                        new DatasetField(
                                "area",
                                "f.region",
                                "varchar",
                                SemanticType.DIMENSION,
                                0,
                                null,
                                "大区"),
                        new DatasetField(
                                "amount",
                                "f.amount",
                                "decimal",
                                SemanticType.MEASURE,
                                0,
                                null,
                                "")),
                sql,
                null,
                List.of());
    }

    @Test
    void failuresAreCountedUntilASyncSucceeds() throws Exception {
        f.sync.save(T, "sam", "sales", true, "03:00", SyncFrequency.DAILY);
        f.sql("ALTER USER sa SET PASSWORD 'other'");
        f.dataSources
                .pool("sales")
                .orElseThrow()
                .unwrap(com.zaxxer.hikari.HikariDataSource.class)
                .close();
        f.clock.at(LocalDate.of(2026, 12, 16), 3, 0);
        assertThat(f.sync.tick()).isEqualTo(1);
        f.clock.at(LocalDate.of(2026, 12, 17), 3, 0);
        assertThat(f.sync.tick()).isEqualTo(1);
        assertThat(f.finished).extracting(SyncRun::failures).containsExactly(1, 2);
        assertThat(f.finished).extracting(SyncRun::failingSince).containsOnly(at(16, 3, 0));
        assertThat(f.sync.schedule(T, "sales").lastOk()).isFalse();
        assertThat(f.dataSources.tables(T, "sales")).isNotEmpty();
    }
}
