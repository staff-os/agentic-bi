package io.staffos.monitor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.Scope;
import io.staffos.monitor.AlertAnalyst.Result;
import io.staffos.monitor.AlertAnalyst.State;
import io.staffos.monitor.AlertIncident.Handling;
import io.staffos.monitor.AlertIncident.Status;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 演示数据在 12-08 至 12-10 植入了华东直播故障，12-11 恢复。按固定时钟逐日检查，核对异常的开始、持续、恢复和处理状态。 */
class AlertIncidentTest {
    private static final LocalDate FIRST = LocalDate.of(2026, 12, 8);

    private final MonitorFixture fx = new MonitorFixture();
    private final MemoryIncidents store = new MemoryIncidents();
    private final AlertIncidents incidents = new AlertIncidents(store, fx.store, fx.clock);

    @BeforeEach
    void follow() {
        fx.service.useIncidents(incidents);
    }

    /** 日 GMV 较上周同日下降超过 15%：只有故障的三天满足。 */
    private static AlertSpec daily(double percent, boolean analyze, Scope... to) {
        return new AlertSpec(
                "gmv",
                Grain.DAY,
                Map.of(),
                "area",
                ConditionGroup.of(Condition.change("wow", Condition.Direction.DOWN, percent)),
                LocalTime.of(9, 0),
                java.util.Arrays.stream(to).map(Scope::userId).toList(),
                Set.of(Channel.INBOX),
                Readiness.NONE,
                analyze);
    }

    private String rule(AlertSpec spec) {
        on(FIRST.minusDays(1));
        return fx.service.create(MonitorFixture.SAM, "日 GMV", spec).item().id();
    }

    /** 把时钟拨到 {@code day} 的次日 10 点，此时检查的「昨天」就是 {@code day}。 */
    private void on(LocalDate day) {
        fx.clock.set(day.plusDays(1).atTime(10, 0).toInstant(ZoneOffset.ofHours(8)));
    }

    private MonitorRun check(String id, LocalDate day) {
        on(day);
        return fx.service.runNow(MonitorFixture.SAM, id);
    }

    private List<String> titles(Scope s) {
        return fx.inboxService.list(s, null).stream().map(InboxMessage::title).toList();
    }

    private AlertIncident only() {
        assertThat(store.all).hasSize(1);
        return store.all.values().iterator().next();
    }

    @Test
    void anAnomalyStartsGoesOnAndRecoversOnce() {
        String id = rule(daily(15, false, MonitorFixture.ALICE));
        check(id, FIRST.minusDays(1));
        assertThat(store.all).isEmpty();

        check(id, FIRST);
        assertThat(only())
                .returns(FIRST, AlertIncident::started)
                .returns(1, AlertIncident::periods)
                .returns("华东 GMV", AlertIncident::subject)
                .returns(Status.OPEN, AlertIncident::status);
        // 同一天再检查一次不重复计数。
        check(id, FIRST);
        assertThat(only().periods()).isEqualTo(1);

        check(id, FIRST.plusDays(1));
        check(id, FIRST.plusDays(2));
        assertThat(only())
                .returns(3, AlertIncident::periods)
                .returns(FIRST, AlertIncident::started);
        assertThat(fx.inboxService.list(MonitorFixture.ALICE, null).getFirst().body().plain())
                .contains("这次异常自 2026-12-08 起，共触发 3 天。");

        MonitorRun over = check(id, FIRST.plusDays(3));
        assertThat(over.summary()).isEqualTo("未触发，恢复 1 项");
        assertThat(over.recipients().getFirst().note()).isEqualTo("华东已恢复");
        assertThat(only())
                .returns(Status.RECOVERED, AlertIncident::status)
                .returns(FIRST.plusDays(3), AlertIncident::recovered);
        check(id, FIRST.plusDays(3));
        check(id, FIRST.plusDays(4));
        assertThat(titles(MonitorFixture.ALICE))
                .containsExactly(
                        "【恢复】日 GMV · 华东", "【告警】日 GMV · 华东", "【告警】日 GMV · 华东", "【告警】日 GMV · 华东");
    }

    @Test
    void aClosedAnomalyIsSilentUntilTheNextOne() {
        String id = rule(daily(15, false, MonitorFixture.ALICE));
        check(id, FIRST);
        incidents.handle(MonitorFixture.ALICE, only().id(), Handling.CLOSED, "  活动调整，预期内 ");
        MonitorRun run = check(id, FIRST.plusDays(1));
        assertThat(run.recipients().getFirst().note()).contains("已关闭，不再提醒");
        assertThat(check(id, FIRST.plusDays(3)).recipients().getFirst().note())
                .isEqualTo("华东已恢复（已关闭，未提醒）");
        assertThat(titles(MonitorFixture.ALICE)).containsExactly("【告警】日 GMV · 华东");
        // 检查只更新进展，不改动收件人填写的内容。
        assertThat(only())
                .returns("活动调整，预期内", AlertIncident::note)
                .returns(Handling.CLOSED, AlertIncident::handling)
                .returns(2, AlertIncident::periods);

        // 恢复之后再次触发是新的异常，重新提醒。
        check(id, FIRST.plusDays(1));
        assertThat(store.all).hasSize(2);
        assertThat(incidents.list(MonitorFixture.ALICE).getFirst().incident().handling())
                .isEqualTo(Handling.NEW);
    }

    @Test
    void peopleHandleOnlyTheirOwn() {
        String id = rule(daily(15, false, MonitorFixture.ALICE, MonitorFixture.SAM));
        check(id, FIRST);
        assertThat(store.all).hasSize(2);
        AlertIncident mine = incidents.list(MonitorFixture.ALICE).getFirst().incident();
        assertThat(mine.user()).isEqualTo("alice");
        for (Scope other : List.of(MonitorFixture.SAM, MonitorFixture.ADMIN)) {
            assertThatThrownBy(() -> incidents.handle(other, mine.id(), Handling.CLOSED, null))
                    .hasMessageContaining("不存在");
        }
        incidents.handle(MonitorFixture.ALICE, mine.id(), Handling.WORKING, null);
        assertThat(incidents.list(MonitorFixture.SAM).getFirst().incident().handling())
                .isEqualTo(Handling.NEW);
        assertThatThrownBy(
                        () -> incidents.handle(MonitorFixture.ALICE, mine.id(), Handling.NEW, null))
                .hasMessageContaining("不能改回待确认");
        assertThatThrownBy(() ->
                        incidents.handle(
                                MonitorFixture.ALICE, mine.id(), Handling.WORKING, "字".repeat(201)))
                .hasMessageContaining("200");
    }

    @Test
    void aPeriodWithoutDataIsNotARecovery() {
        String id = rule(daily(15, false, MonitorFixture.ALICE));
        check(id, FIRST);
        // 演示数据只到 12-14，之后没有数据。
        check(id, LocalDate.of(2026, 12, 20));
        assertThat(only().status()).isEqualTo(Status.OPEN);
    }

    @Test
    void aChangedRuleStopsFollowingAndADeletedOneForgets() {
        AlertSpec spec = daily(15, false, MonitorFixture.ALICE);
        String id = rule(spec);
        check(id, FIRST);
        long version = fx.store.find(id).orElseThrow().version();
        // 只改名不影响跟踪，改条件后无从判断是否恢复。
        fx.service.update(MonitorFixture.SAM, id, version, "新名称", spec);
        assertThat(only().status()).isEqualTo(Status.OPEN);
        version = fx.store.find(id).orElseThrow().version();
        fx.service.update(
                MonitorFixture.SAM, id, version, "新名称", daily(50, false, MonitorFixture.ALICE));
        assertThat(only().status()).isEqualTo(Status.ENDED);
        fx.service.delete(MonitorFixture.SAM, id);
        assertThat(store.all).isEmpty();
    }

    @Test
    void anAnomalyIsAnalyzedOnceWhileItGoesOn() {
        List<String> asked = new ArrayList<>();
        State[] state = {State.FAILED};
        fx.service.useAnalyst(
                (request, scope) -> {
                    asked.add(scope.userId());
                    return new Result(state[0], "变化集中在「直播」。");
                },
                new MemoryAnalysisLog(),
                5);
        String id = rule(daily(15, true, MonitorFixture.ALICE));
        check(id, FIRST);
        assertThat(only().analyzed()).isFalse();
        // 第一天分析失败，第二天补上；之后不再重复。
        state[0] = State.CONCLUDED;
        check(id, FIRST.plusDays(1));
        assertThat(only().analyzed()).isTrue();
        check(id, FIRST.plusDays(2));
        assertThat(asked).hasSize(2);
        assertThat(fx.inboxService.list(MonitorFixture.ALICE, null).getFirst().body().plain())
                .contains("这次异常已自动分析过");
    }
}
