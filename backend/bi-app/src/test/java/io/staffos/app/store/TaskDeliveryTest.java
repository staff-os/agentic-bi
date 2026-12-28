package io.staffos.app.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.staffos.app.config.EnterpriseProperties;
import io.staffos.app.diagnostics.TaskCycleLedger;
import io.staffos.app.diagnostics.TaskDelivery;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.dashboard.DashboardCodec;
import io.staffos.monitor.Channel;
import io.staffos.monitor.MonitorCodec;
import io.staffos.query.protocol.QueryParser;
import io.staffos.scheduler.ReportOutcome;
import io.staffos.scheduler.ReportSchedule;
import io.staffos.scheduler.ReportScheduler;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

class TaskDeliveryTest {
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-14T10:00:00Z"), ZoneOffset.UTC);
    private final JdbcClient db = OperationsTest.database();
    private final JsonMapper json = JsonMapper.builder().build();
    private final Scope admin = new Scope("tenant", "w", "a", Set.of("admin"), Map.of(), 3);
    private final TaskCycleLedger ledger =
            new TaskCycleLedger(db, clock, new SimpleMeterRegistry(), json);
    private final JdbcReportStore store = new JdbcReportStore(db, json);
    private final TaskDelivery service =
            new TaskDelivery(
                    db,
                    new JdbcMonitorStore(
                            db, new MonitorCodec(new DashboardCodec(new QueryParser()))),
                    clock,
                    ZoneOffset.UTC,
                    json,
                    15);

    private ReportSchedule plan(String id) {
        return new ReportSchedule(
                id,
                "原文不可见",
                admin,
                "weekly-business-report",
                "0 0 9 * * *",
                "UTC",
                Map.of("hold", true),
                List.of("test@example.org"),
                true,
                clock.instant().minusSeconds(172800),
                List.of(Channel.EMAIL),
                List.of(),
                ReportSchedule.Basis.OWNER,
                List.of());
    }

    private ReportScheduler scheduler() {
        var push = new EnterprisePush(new EnterpriseProperties(List.of(), List.of(), null), json);
        var channel =
                new OutboxDeliveryChannel(
                        db,
                        new OutboxMail(db, clock, push),
                        store,
                        new ReportRecipients(new JdbcUserDirectory(db), push, clock, List.of()));
        var scheduler =
                new ReportScheduler(
                        clock,
                        (schedule, user) -> {
                            if ("bad".equals(schedule.id())) {
                                throw new IllegalStateException("不得复制");
                            }
                            return new ReportOutcome(true, "原文不可见", "正文不可见", "HIGH", List.of());
                        },
                        channel,
                        store);
        scheduler.observeCycles(ledger::record);
        return scheduler;
    }

    @Test
    void missedAndWaitedRunsAreNotSentByDiagnostics() {
        var scheduler = scheduler();
        scheduler.register(plan("hold"));
        var before = service.read(admin, 72);
        assertThat(before.due()).isEqualTo(2);
        assertThat(before.unstarted()).isOne();
        assertThat(before.missed()).isOne();
        assertThat(before.eligible()).isEqualTo(2);
        assertThat(before.onTime()).isZero();
        scheduler.useLateness(s -> "迟到");
        assertThat(scheduler.tick()).isEmpty();
        assertThat(scheduler.tick()).isEmpty();
        var waiting = service.read(admin, 72);
        assertThat(waiting.waiting()).isOne();
        assertThat(waiting.missed()).isOne();
        assertThat(waiting.channels()).isEmpty();
        scheduler.useLateness(s -> null);
        assertThat(scheduler.tick()).hasSize(1);
        assertThat(scheduler.tick()).isEmpty();
        var sent = service.read(admin, 72);
        assertThat(sent.waiting()).isZero();
        assertThat(sent.due()).isEqualTo(2);
        assertThat(sent.eligible()).isEqualTo(2);
        assertThat(sent.missed()).isOne();
        assertThat(sent.backlog()).isOne();
        assertThat(sent.channels().getFirst().items()).isOne();
        assertThat(service.read(admin, 24).due()).isOne();
        assertThat(service.read(admin, 24).missed()).isZero();
        assertThat(json.writeValueAsString(sent))
                .doesNotContain("原文不可见", "正文不可见", "迟到", "test@example.org");
        assertThat(
                        service.read(new Scope("other", "w", "a", Set.of("admin"), Map.of(), 3), 72)
                                .due())
                .isZero();
        assertThatThrownBy(() ->
                        service.read(
                                new Scope("tenant", "w", "a", Set.of("analyst"), Map.of(), 3), 24))
                .isInstanceOf(BiException.class);
    }

    @Test
    void failureAndManualRunNeverTurnIntoOnTimeDelivery() {
        var scheduler = scheduler();
        scheduler.register(plan("bad"));
        scheduler.runNow("bad");
        scheduler.tick();
        var report = service.read(admin, 24);
        assertThat(report.manual()).isOne();
        assertThat(report.eligible()).isOne();
        assertThat(report.onTime()).isZero();
        assertThat(report.tasks().getFirst().failed()).isOne();
        assertThat(report.channels()).isEmpty();
        assertThat(report.toString()).doesNotContain("不得复制");
    }
}
