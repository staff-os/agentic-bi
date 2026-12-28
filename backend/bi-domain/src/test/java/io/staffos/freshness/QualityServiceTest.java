package io.staffos.freshness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.quality.QualityResult;
import io.staffos.quality.QualityResult.Finding;
import io.staffos.quality.QualityResult.Outcome;
import io.staffos.quality.QualityRule;
import io.staffos.quality.QualityRule.NullLimit;
import io.staffos.quality.QualityService;
import io.staffos.quality.QualityService.QualitySummary;
import io.staffos.quality.QualityStore;
import io.staffos.query.exec.JdbcQueryExecutor;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class QualityServiceTest {
    private static final String KEY = "ds_sales";
    private static final Scope SAM = scope("t1", 3);
    private static final QualityRule ALL =
            new QualityRule(
                    true, List.of(new NullLimit("amount", 10)), List.of("dt", "amount"), 50);

    private FreshnessFixture f;
    private final Memory store = new Memory();
    private final List<String> told = new ArrayList<>();
    private QualityService service;

    private static Scope scope(String tenant, int clearance) {
        return new Scope(tenant, "w1", "sam", Set.of(Scope.DATA_STEWARD), Map.of(), clearance);
    }

    @BeforeEach
    void open() throws SQLException {
        f = new FreshnessFixture();
        f.sql("DELETE FROM fct");
        // 12-07 到 12-14 每天 10 行，每行金额不同
        for (int d = 7; d <= 14; d++) {
            day(LocalDate.of(2026, 12, d), 10);
        }
        service =
                new QualityService(
                        f.semantics,
                        f.service,
                        new JdbcQueryExecutor(f.dataSources::pool),
                        store,
                        (entry, ds, result) -> told.add(entry.tenant() + ":" + result.failing()),
                        f.clock,
                        FreshnessFixture.ZONE);
    }

    @AfterEach
    void close() throws SQLException {
        f.close();
    }

    private void day(LocalDate day, int rows) throws SQLException {
        f.sql(
                "INSERT INTO fct SELECT DATE '"
                        + day
                        + "', 'e', \"X\" FROM SYSTEM_RANGE(1, "
                        + rows
                        + ")");
    }

    private QualityResult result() {
        return service.get(SAM, KEY).result();
    }

    private Finding finding(String id) {
        return result().findings().stream()
                .filter(x -> x.id().equals(id))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void savingChecksTheLatestDayAtOnce() {
        var saved = service.save(SAM, KEY, ALL);
        assertThat(saved.dated()).isTrue();
        // 关联表上的字段不能检查
        assertThat(saved.fields()).extracting("key").containsExactly("dt", "amount");
        QualityResult r = result();
        assertThat(r.error()).isNull();
        assertThat(r.day()).isEqualTo("2026-12-14");
        assertThat(r.rows()).isEqualTo(10);
        assertThat(r.failing()).isEmpty();
        assertThat(r.findings()).extracting(Finding::outcome).containsOnly(Outcome.PASS);
        assertThat(finding("rows").detail()).isEqualTo("10 行，前 7 天的中位数为 10 行，变化 +0.0%（上限 ±50%）");
        assertThat(finding("null:amount").detail()).isEqualTo("0.00%（0 / 10 行，上限 10%）");
        assertThat(told).isEmpty();
        assertThat(service.list("t1"))
                .containsExactly(new QualitySummary(KEY, 0, r.checkedAt(), Outcome.PASS));
    }

    @Test
    void aNewDayIsCheckedOnceAndEachProblemIsToldOnce() throws Exception {
        service.save(SAM, KEY, ALL);
        assertThat(service.tick()).isZero();

        LocalDate next = LocalDate.of(2026, 12, 15);
        f.sql(
                "INSERT INTO fct VALUES (DATE '2026-12-15', 'e', 7), (DATE '2026-12-15', 'e', 7),"
                        + " (DATE '2026-12-15', 'e', NULL)");
        f.clock.at(next.plusDays(1), 7, 0);
        f.service.tick();
        assertThat(service.tick()).isEqualTo(1);
        assertThat(result().day()).isEqualTo(next);
        assertThat(result().failing()).containsExactly("rows", "null:amount", "keys");
        assertThat(finding("rows").detail()).contains("3 行", "-70.0%");
        assertThat(finding("null:amount").detail()).startsWith("33.33%（1 / 3 行");
        assertThat(finding("keys").detail()).isEqualTo("1 组主键重复，涉及 2 行");
        assertThat(service.list("t1"))
                .containsExactly(new QualitySummary(KEY, 3, result().checkedAt(), Outcome.FAIL));

        // 未恢复时每小时复查，不重复提醒
        f.clock.now = f.clock.now.plusSeconds(1800);
        assertThat(service.tick()).isZero();
        f.clock.now = f.clock.now.plusSeconds(1800);
        assertThat(service.tick()).isEqualTo(1);
        assertThat(told).containsExactly("t1:[rows, null:amount, keys]");

        // 补数后收到更新通知，立即复查并恢复
        f.sql("DELETE FROM fct WHERE dt = DATE '2026-12-15'");
        day(next, 11);
        f.clock.now = f.clock.now.plusSeconds(60);
        f.service.updated("t1", KEY);
        assertThat(service.tick()).isEqualTo(1);
        assertThat(result().failing()).isEmpty();
        assertThat(told).hasSize(1);
    }

    @Test
    void anUpdateNotificationChecksAgain() throws Exception {
        service.save(SAM, KEY, ALL);
        f.sql("DELETE FROM fct WHERE dt = DATE '2026-12-14' AND amount > 1");
        f.clock.now = f.clock.now.plusSeconds(60);
        assertThat(service.tick()).isZero();
        f.service.updated("t1", KEY);
        f.clock.now = f.clock.now.plusSeconds(1);
        assertThat(service.tick()).isEqualTo(1);
        assertThat(result().failing()).containsExactly("rows");
        assertThat(service.tick()).isZero();
    }

    @Test
    void todayIsLeftOutWhileItIsStillGrowing() throws Exception {
        day(LocalDate.of(2026, 12, 15), 1);
        f.declare("T+0 06:00");
        service.save(SAM, KEY, ALL);
        assertThat(result().day()).isEqualTo("2026-12-14");
        assertThat(result().failing()).isEmpty();
    }

    @Test
    void anHourlyDatasetIsCheckedAfterItsLastHour() throws Exception {
        f.sql("ALTER TABLE fct ADD COLUMN h VARCHAR(10)", "UPDATE fct SET h = '2026121421'");
        f.declare("H+2 @h");
        service.save(SAM, KEY, ALL);
        assertThat(result().day()).isEqualTo("2026-12-13");
        f.declare("H+2 08:00-22:00 @h");
        service.check(SAM, KEY);
        assertThat(result().day()).isEqualTo("2026-12-14");
    }

    @Test
    void shortHistoryCannotBeCompared() throws Exception {
        f.sql("DELETE FROM fct WHERE dt < DATE '2026-12-12'");
        service.save(SAM, KEY, ALL);
        assertThat(finding("rows").outcome()).isEqualTo(Outcome.UNKNOWN);
        assertThat(service.list("t1"))
                .containsExactly(new QualitySummary(KEY, 0, result().checkedAt(), Outcome.UNKNOWN));
        assertThat(finding("rows").detail()).contains("只有 2 天有数据");
        assertThat(result().failing()).isEmpty();
    }

    @Test
    void aBrokenCheckKeepsWhatFailedAndSaysNothingAboutTheDatabase() throws Exception {
        f.sql("UPDATE fct SET amount = NULL WHERE dt = DATE '2026-12-14'");
        service.save(
                SAM, KEY, new QualityRule(true, List.of(new NullLimit("amount", 0)), null, null));
        assertThat(told).hasSize(1);
        f.sql("ALTER TABLE fct RENAME COLUMN amount TO amount2");
        service.check(SAM, KEY);
        assertThat(result().error()).isEqualTo("取数失败或超时，请确认检查的字段仍然存在");
        assertThat(result().failing()).containsExactly("null:amount");
        assertThat(service.list("t1"))
                .containsExactly(new QualitySummary(KEY, 0, result().checkedAt(), Outcome.UNKNOWN));
        f.sql("ALTER TABLE fct RENAME COLUMN amount2 TO amount");
        service.check(SAM, KEY);
        assertThat(result().error()).isNull();
        assertThat(told).hasSize(1);
    }

    @Test
    void aNewTableBindingHidesPreviousResultsUntilTheNextCheck() throws Exception {
        f.sql("UPDATE fct SET amount = NULL WHERE dt = DATE '2026-12-14'");
        var saved =
                service.save(
                        SAM,
                        KEY,
                        new QualityRule(true, List.of(new NullLimit("amount", 0)), null, null));
        assertThat(saved.result().failing()).containsExactly("null:amount");
        assertThat(told).hasSize(1);

        f.publish(FreshnessFixture.segmented("fct_old"));
        var pending = service.get(SAM, KEY);
        assertAll(
                () -> assertThat(service.list("t1")).isEmpty(),
                () -> assertThat(pending.result()).isNull());
        assertThat(pending.rule()).isEqualTo(saved.rule());
        assertThat(pending.ruleRev()).isEqualTo(saved.ruleRev());
        assertThat(pending.appliedSeq()).isEqualTo(saved.appliedSeq());

        assertThat(service.tick()).isEqualTo(1);
        var checked = service.get(SAM, KEY);
        assertThat(checked.appliedSeq()).isGreaterThan(saved.appliedSeq());
        assertThat(service.list("t1"))
                .containsExactly(
                        new QualitySummary(KEY, 1, checked.result().checkedAt(), Outcome.FAIL));
        assertThat(told).hasSize(1);
    }

    @Test
    void rulesAreCheckedAndBelongToOneTenant() {
        assertThatThrownBy(() -> service.save(SAM, KEY, new QualityRule(true, null, null, null)))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("至少设置一项");
        assertThatThrownBy(() ->
                        service.save(SAM, KEY, new QualityRule(true, null, List.of("area"), null)))
                .hasMessageContaining("不在主表上");
        assertThatThrownBy(() ->
                        service.save(
                                SAM, KEY, new QualityRule(true, null, List.of("dt", "dt"), null)))
                .hasMessageContaining("只能选择一次");
        assertThatThrownBy(() -> service.save(SAM, KEY, new QualityRule(true, null, null, 5)))
                .hasMessageContaining("10% 到 500%");
        assertThatThrownBy(() -> service.check(SAM, KEY)).hasMessageContaining("请先设置检查项");
        service.save(SAM, KEY, ALL);
        Scope other = scope("t2", 3);
        assertThat(service.get(other, KEY).rule()).isEqualTo(QualityRule.NONE);
        assertThat(service.get(other, KEY).result()).isNull();
        assertThat(service.list("t2")).isEmpty();
    }

    private static final class Memory implements QualityStore {
        final Map<String, Entry> entries = new LinkedHashMap<>();

        @Override
        public Optional<Entry> find(String tenant, String dataset) {
            return Optional.ofNullable(entries.get(tenant + "/" + dataset));
        }

        @Override
        public List<Entry> enabled() {
            return entries.values().stream().filter(e -> e.rule().enabled()).toList();
        }

        @Override
        public List<Entry> list(String tenant) {
            return entries.values().stream().filter(e -> e.tenant().equals(tenant)).toList();
        }

        @Override
        public Entry save(Entry e) {
            entries.put(e.tenant() + "/" + e.dataset(), e);
            return e;
        }

        @Override
        public Optional<Run> begin(
                Entry e,
                String binding,
                boolean dated,
                LocalDate day,
                Instant notified,
                Instant start) {
            return Optional.of(
                    new Run(e, e.appliedSeq() + 1, binding, dated, day, notified, start));
        }

        @Override
        public boolean finish(Run run, QualityResult r, boolean current) {
            Entry e = run.entry();
            if (!current) {
                return false;
            }
            save(
                    new Entry(
                            e.tenant(),
                            e.dataset(),
                            e.rule(),
                            e.updatedBy(),
                            e.updatedAt(),
                            r.after(e.result()),
                            e.ruleRev(),
                            run.seq(),
                            run.binding()));
            return r.error() == null
                    && !(e.result() == null ? List.of() : e.result().failing())
                            .containsAll(r.failing());
        }

        @Override
        public void maintain(Instant now) {}
    }
}
