package io.staffos.app.diagnostics;

import io.micrometer.core.instrument.MeterRegistry;
import io.staffos.monitor.MonitorService;
import io.staffos.monitor.TaskCycle;
import io.staffos.scheduler.ReportScheduler;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 只在调度器实际决定等待、领取或完成时记账，读取诊断不触发任何任务。 */
@Component
public class TaskCycleLedger {
    private final JdbcClient db;
    private final Clock clock;
    private final MeterRegistry meters;
    private final JsonMapper json;

    public TaskCycleLedger(JdbcClient db, Clock clock, MeterRegistry meters, JsonMapper json) {
        this.db = db;
        this.clock = clock;
        this.meters = meters;
        this.json = json;
    }

    @Autowired
    void attach(ReportScheduler reports, MonitorService monitors) {
        reports.observeCycles(this::record);
        monitors.observeCycles(this::record);
    }

    /** 旧版周报计划的租户只存在于创建者身份，升级时整理归属，拒绝无法确认的计划。 */
    @EventListener(ApplicationReadyEvent.class)
    void linkPlans() {
        try {
            var owners =
                    db.sql("SELECT id,payload FROM report_plan WHERE diagnostic_tenant IS NULL")
                            .query((r, i) ->
                                    new Owner(
                                            r.getString(1),
                                            json.readTree(r.getString(2))
                                                    .at("/owner/tenant")
                                                    .asString("")))
                            .list();
            for (var owner : owners) {
                if (!owner.tenant().isBlank()) {
                    db.sql(
                                    "UPDATE report_plan SET diagnostic_tenant=? WHERE id=? AND"
                                            + " diagnostic_tenant IS NULL")
                            .params(owner.tenant(), owner.id())
                            .update();
                }
            }
        } catch (RuntimeException failure) {
            dropped();
        }
    }

    private record Owner(String id, String tenant) {}

    public void record(TaskCycle.Event event) {
        try {
            var k = event.key();
            var due = Timestamp.from(k.due());
            var at = Timestamp.from(clock.instant());
            int updated =
                    db.sql(
                                    """
                                    UPDATE task_cycle SET phase=?,observed_at=?,requested=?,inbox=?
                                    WHERE tenant=? AND task_id=? AND fired_at=? AND manual=?
                                    AND (phase='WAITING' OR (phase='RUNNING' AND ?<>'WAITING'))
                                    """)
                            .params(
                                    event.phase(),
                                    at,
                                    event.requested(),
                                    event.inbox(),
                                    k.tenant(),
                                    k.task(),
                                    due,
                                    k.manual(),
                                    event.phase())
                            .update();
            if (updated == 0) {
                db.sql(
                                """
                                INSERT INTO task_cycle(tenant,task_id,kind,fired_at,manual,first_due,cadence,zone,phase,observed_at,requested,inbox)
                                VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                                """)
                        .params(
                                k.tenant(),
                                k.task(),
                                k.kind(),
                                due,
                                k.manual(),
                                Timestamp.from(k.first()),
                                k.cron(),
                                k.zone(),
                                event.phase(),
                                at,
                                event.requested(),
                                event.inbox())
                        .update();
            }
        } catch (DuplicateKeyException duplicate) {
            // 过期的观察或另一节点已登记的相同周期不得覆盖终态。
        } catch (RuntimeException failure) {
            dropped();
        }
    }

    @Scheduled(initialDelayString = "PT90S", fixedDelayString = "PT6H")
    public void clean() {
        try {
            db.sql("DELETE FROM task_cycle WHERE fired_at<?")
                    .param(Timestamp.from(clock.instant().minus(Duration.ofDays(8))))
                    .update();
        } catch (RuntimeException failure) {
            dropped();
        }
    }

    private void dropped() {
        try {
            meters.counter("bi.telemetry.dropped").increment();
        } catch (RuntimeException ignored) {
            /* 观测链路失效也不能影响业务调度。 */
        }
    }
}
