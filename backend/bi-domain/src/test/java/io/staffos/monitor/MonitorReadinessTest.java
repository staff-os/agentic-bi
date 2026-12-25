package io.staffos.monitor;

import static io.staffos.monitor.MonitorFixture.ALICE;
import static io.staffos.monitor.MonitorFixture.ZONE;
import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.dashboard.FilterState;
import io.staffos.monitor.MonitorRun.Status;
import io.staffos.monitor.MonitorService.ItemView;
import io.staffos.monitor.MonitorSpec.AlertSpec;
import io.staffos.monitor.MonitorSpec.SubscriptionSpec;
import io.staffos.monitor.Readiness.OnTimeout;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class MonitorReadinessTest {
    private static final LocalDate MONDAY = LocalDate.of(2026, 12, 21);
    private final MonitorFixture fx = new MonitorFixture();
    private final MonitorService service = fx.service;

    /** Late until switched; records what it was asked. */
    private boolean late = true;

    private final List<String> asked = new ArrayList<>();
    private @Nullable LocalDate through;

    MonitorReadinessTest() {
        service.useReadiness((tenant, metrics, day) -> {
            asked.addAll(metrics);
            through = day;
            return late
                    ? new DataReadiness.Check(
                            false, "交易渠道日汇总 截至 12-19，应为 12-20", LocalDate.of(2026, 12, 19))
                    : new DataReadiness.Check(true, "", LocalDate.of(2026, 12, 20));
        });
    }

    private void at(LocalDate day, int hour, int minute) {
        fx.clock.set(day.atTime(hour, minute).atZone(ZONE).toInstant());
    }

    private SubscriptionSpec weekly(Readiness r) {
        return new SubscriptionSpec(
                fx.weekly(),
                List.of(),
                FilterState.NONE,
                Cadence.weekly(List.of(DayOfWeek.MONDAY), LocalTime.of(9, 0)),
                List.of("alice"),
                Set.of(Channel.INBOX),
                false,
                r);
    }

    private static Instant nine() {
        return MONDAY.atTime(9, 0).atZone(ZONE).toInstant();
    }

    @Test
    void aSubscriptionWaitsForItsDataAndSendsWhenItArrives() {
        ItemView v = service.create(ALICE, "周报", weekly(new Readiness(true, 4, OnTimeout.SEND)));
        at(MONDAY, 9, 1);
        assertThat(service.tick()).isEmpty();
        assertThat(asked).contains("gmv");
        assertThat(service.get(ALICE, v.item().id()).waiting())
                .isEqualTo("等待数据更新：交易渠道日汇总 截至 12-19，应为 12-20（最晚等到 12-21 13:00）");

        late = false;
        at(MONDAY, 10, 30);
        MonitorRun run = service.tick().getFirst();
        assertThat(run.status()).isEqualTo(Status.SENT);
        assertThat(run.firedAt()).isEqualTo(nine());
        assertThat(run.summary()).doesNotContain("未就绪");
        assertThat(service.get(ALICE, v.item().id()).waiting()).isNull();
        assertThat(fx.inboxService.list(ALICE, null).getFirst().body().plain())
                .contains("数据截至 2026-12-20");
    }

    @Test
    void afterTheHoldItSendsWithAWarningOrSkips() {
        service.create(ALICE, "周报", weekly(new Readiness(true, 1, OnTimeout.SEND)));
        service.create(ALICE, "周报二", weekly(new Readiness(true, 1, OnTimeout.SKIP)));
        at(MONDAY, 9, 59);
        assertThat(service.tick()).isEmpty();
        at(MONDAY, 10, 0);
        List<MonitorRun> ran = service.tick();
        assertThat(ran)
                .extracting(MonitorRun::status)
                .containsExactlyInAnyOrder(Status.SENT, Status.SKIPPED);
        assertThat(ran)
                .extracting(MonitorRun::summary)
                .containsExactlyInAnyOrder(
                        "数据未就绪仍发送 · 已发送 1 人", "等待数据超时，本次未发送：交易渠道日汇总 截至 12-19，应为 12-20");
        assertThat(fx.inboxService.list(ALICE, null))
                .singleElement()
                .satisfies(m ->
                        assertThat(m.body().plain())
                                .contains("数据可能未更新")
                                .contains("数据截至 2026-12-19"));
        assertThat(service.tick()).isEmpty();
    }

    @Test
    void itemsThatDoNotWaitAndManualRunsSendRightAway() {
        service.create(ALICE, "周报", weekly(Readiness.NONE));
        ItemView v = service.create(ALICE, "周报二", weekly(Readiness.DEFAULT));
        assertThat(service.runNow(ALICE, v.item().id()).status()).isEqualTo(Status.SENT);
        at(MONDAY, 9, 1);
        assertThat(service.tick()).singleElement().returns(Status.SENT, MonitorRun::status);
    }

    @Test
    void anAlertNeedsDataThroughTheEndOfItsPeriod() {
        AlertSpec a =
                new AlertSpec(
                        "gmv",
                        Grain.WEEK,
                        Map.of(),
                        null,
                        Condition.threshold(">", 0),
                        LocalTime.of(9, 0),
                        List.of("alice"),
                        Set.of(Channel.INBOX),
                        Readiness.DEFAULT);
        service.create(ALICE, "GMV", a);
        at(MONDAY, 9, 1);
        assertThat(service.tick()).isEmpty();
        assertThat(through).isEqualTo(LocalDate.of(2026, 12, 20));
    }

    @Test
    void aFailingCheckNeverBlocksASend() {
        service.useReadiness((tenant, metrics, day) -> {
            throw new IllegalStateException("boom");
        });
        service.create(ALICE, "周报", weekly(Readiness.DEFAULT));
        at(MONDAY, 9, 1);
        assertThat(service.tick()).singleElement().returns(Status.SENT, MonitorRun::status);
    }

    @Test
    void theCodecKeepsReadinessAndOlderItemsNeverWait() {
        MonitorCodec codec = new MonitorCodec(fx.dashboardCodec);
        SubscriptionSpec s = weekly(new Readiness(true, 8, OnTimeout.SKIP));
        assertThat(codec.read(codec.write(s)).readiness()).isEqualTo(s.readiness());
        String old = codec.write(s).replaceAll(",\"readiness\":\\{[^}]*}", "");
        assertThat(codec.read(old).readiness()).isEqualTo(Readiness.NONE);
    }
}
