package io.staffos.app.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.staffos.agent.event.EventType;
import io.staffos.common.BiException;
import io.staffos.common.OperationContext;
import io.staffos.common.OperationContext.Outcome;
import io.staffos.common.OperationContext.Stage;
import io.staffos.common.Scope;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import tools.jackson.databind.json.JsonMapper;

class OperationTest {
    private final Scope user = new Scope("t1", "w", "alice", Set.of(), Map.of(), 1);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final DriverManagerDataSource source =
            new DriverManagerDataSource(
                    "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
                    "sa",
                    "");
    private final JdbcClient db = JdbcClient.create(source);
    private Diagnostics service = diagnostics(30000);

    private Diagnostics diagnostics(long askMs) {
        return new Diagnostics(db, JsonMapper.builder().build(), meters, askMs, 10000, 7);
    }

    @AfterEach
    void close() {
        service.close();
        meters.close();
        db.sql("SHUTDOWN").update();
    }

    private void schema() {
        new ResourceDatabasePopulator(
                        new ClassPathResource("db/migration/V1__platform.sql"),
                        new ClassPathResource("db/migration/V58__operation_diagnostics.sql"))
                .execute(source);
        db.sql("INSERT INTO chat_session VALUES ('s1','t1','alice','title',CURRENT_TIMESTAMP)")
                .update();
    }

    private static void await(BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (done.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("未观察到预期状态");
    }

    @Test
    void missingTerminalIsCountedOnceAndLateCompletionRetainsDelay() throws Exception {
        // 仅本用例需要真实超时，其余用例沿用长时限，避免机器繁忙时误判为 TIMEOUT。
        service.close();
        service = diagnostics(30);
        schema();
        var op = new Operation(user, "ASK", service);
        op.response(202, "s1");
        op.started(Stage.MODEL);
        await(() ->
                db.sql("SELECT COUNT(*) FROM operation_diagnostic").query(Integer.class).single()
                        == 1);
        await(() -> service.read(user, op.id()).status().equals("TIMEOUT"));
        assertThat(service.read(user, op.id()).reason()).isEqualTo("MISSING_TERMINAL");
        service.expire();
        service.expire();
        await(() -> meters.counter("bi.operation.overdue").count() == 1);
        op.finished(Stage.MODEL, 100, "timeout");
        op.outcome(Outcome.MODEL_FALLBACK);
        op.outcome(Outcome.DATA);
        var completed = op.prepare("s1", EventType.TURN_DONE, Map.of());
        assertThat(completed).isNotNull();
        op.committed(completed);
        op.committed(completed);
        assertThat(op.prepare("s1", EventType.TURN_DONE, Map.of())).isNull();
        assertThat(meters.counter("bi.operation.duplicate").count()).isOne();
        await(() -> service.read(user, op.id()).status().equals("COMPLETED"));
        var late = service.read(user, op.id());
        assertThat(late.late()).isTrue();
        assertThat(late.fallback()).isTrue();
        assertThat(late.reason()).isEqualTo("MODEL_TIMEOUT");
        assertThat(meters.counter("bi.operation.overdue").count()).isOne();
        assertThat(meters.get("bi.operation.completed").counter().count()).isOne();
        db.sql("DELETE FROM chat_session").update();
        assertThatThrownBy(() -> service.read(user, op.id())).isInstanceOf(BiException.class);
    }

    @Test
    void resultClassificationNeverCopiesTextOrTreatsBlockedAnswersAsData() {
        var op = new Operation(user, "ASK", service);
        op.outcome(Outcome.QUALITY_HELD);
        op.prepare("s1", EventType.ANSWER, Map.of("result", "sensitive"));
        var end = op.prepare("s1", EventType.TURN_DONE, Map.of());
        assertThat(end.outcome()).isEqualTo("QUALITY_HELD");
        assertThat(end.toString()).doesNotContain("sensitive");
        var bad = new Operation(user, "CONFIRM", service);
        bad.prepare("s1", EventType.NODE_FAILED, Map.of());
        assertThat(bad.prepare("s1", EventType.TURN_DONE, Map.of()).status()).isEqualTo("FAILED");
        var stop = new Operation(user, "CONFIRM", service);
        stop.prepare("s1", EventType.NODE_FAILED, Map.of());
        assertThat(stop.prepare("s1", EventType.TURN_DONE, Map.of("stopped", true)).status())
                .isEqualTo("STOPPED");
        var plan = new Operation(user, "ASK", service);
        assertThat(plan.prepare("s1", EventType.TURN_DONE, Map.of("awaiting", "plan")).outcome())
                .isEqualTo("CONFIRMATION");
        var clarify = new Operation(user, "ASK", service);
        assertThat(
                        clarify.prepare(
                                        "s1",
                                        EventType.TURN_DONE,
                                        Map.of("awaiting", "clarification"))
                                .outcome())
                .isEqualTo("CLARIFICATION");
    }

    @Test
    void initialProjectionIsSynchronousAndIdempotent() throws Exception {
        schema();
        var op = new Operation(user, "ASK", service);
        op.response(202, "s1");
        op.response(202, "s1");
        var immediate = service.read(user, op.id());
        assertThat(immediate.status()).isEqualTo("RUNNING");
        assertThat(
                        meters.counter(
                                        "bi.operation.acceptance",
                                        "entry",
                                        "ASK",
                                        "result",
                                        "accepted")
                                .count())
                .isOne();
        var terminal = op.prepare("s1", EventType.TURN_DONE, Map.of());
        assertThat(terminal).isNotNull();
        op.committed(terminal);
        await(() -> service.read(user, op.id()).status().equals("COMPLETED"));
        service.projectInitial(user.tenant(), user.userId(), "s1", terminal);
        assertThat(meters.counter("bi.operation.duplicate").count()).isZero();
        service.project(user.tenant(), user.userId(), "s1", terminal);
        await(() -> meters.counter("bi.operation.duplicate").count() == 1);
    }

    @Test
    void failedProjectionOverridesRunningInitialRow() throws Exception {
        schema();
        var op = new Operation(user, "ASK", service);
        op.response(202, "s1");
        assertThat(service.read(user, op.id()).status()).isEqualTo("RUNNING");
        op.failed();
        await(() -> service.read(user, op.id()).status().equals("FAILED"));
        assertThat(service.read(user, op.id()).reason()).isEqualTo("INTERNAL");
        assertThat(meters.counter("bi.operation.duplicate").count()).isZero();
    }

    @Test
    void collectorUnavailableDoesNotBreakTurnOrRetainContext() {
        service.close();
        try (var binding = OperationContext.bind(new Operation(user, "ASK", service))) {
            var terminal = service.prepare("s1", EventType.TURN_DONE, Map.of());
            assertThat(terminal.encoded()).contains("COMPLETED");
            terminal.commit().run();
            assertThat(meters.counter("bi.telemetry.dropped").count()).isOne();
        }
        assertThat(OperationContext.current()).isNull();
    }
}
