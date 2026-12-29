package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.QualityLookup;
import io.staffos.query.result.QueryResult;
import io.staffos.query.time.HolidayCalendar;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class QuestionTimeTest {
    private final AgentFixture fixture = new AgentFixture();
    private final io.staffos.common.Scope actor = DemoModel.steward("ops");
    private final String session = fixture.agent.createSession(actor, "时间").id();

    private SessionEvent ask(String message) {
        var before = fixture.events.after(session, 0).size();
        fixture.agent.ask(session, message, actor);
        var events = fixture.events.after(session, before);
        assertThat(events).extracting(SessionEvent::type).containsOnlyOnce(EventType.TURN_DONE);
        return events.stream()
                .filter(e -> EventType.ANSWER.equals(e.type()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(events));
    }

    @Test
    void automaticAndUserTimeRemainDistinctAndCrossMonthDoesNotDrift() {
        var event = ask("GMV是多少");
        var result = (QueryResult) event.payload().get("result");
        assertThat(((SemanticQuery) event.payload().get("query")).time()).isNull();
        var effective = (SemanticQuery) event.payload().get("effectiveQuery");
        assertThat(effective.time().range().relative()).isEqualTo("this_month");
        assertThat(result.lineage().resolvedTime().start()).hasToString("2026-12-01");
        var nextMonth = EditHistory.context(event, () -> LocalDate.of(2027, 1, 2));
        assertThat(nextMonth.dates().start()).hasToString("2026-12-01");
        assertThat(nextMonth.dates().end()).hasToString("2026-12-15");
        var second = ask("按大区拆开");
        assertThat(((QueryResult) second.payload().get("result")).lineage().resolvedTime())
                .isEqualTo(result.lineage().resolvedTime());
    }

    @Test
    void snapshotFollowUpStaysOnTheDayThatWasActuallyRead() {
        var first = ask("期末库存是多少");
        var original = (QueryResult) first.payload().get("result");
        var day = original.lineage().resolvedTime().end();
        assertThat(day).hasToString("2026-12-14");
        new org.springframework.jdbc.core.JdbcTemplate(fixture.warehouse)
                .update("INSERT INTO fct_inventory_di VALUES ('2026-12-15','SH','食品',999)");
        var split = (QueryResult) ask("按大区拆开").payload().get("result");
        assertThat(split.lineage().resolvedTime().end()).isEqualTo(day);
        assertThat(split.rows()).hasSize(3);
    }

    @Test
    void incompatibleDefaultsDoNotExecuteOrStartAPlan() {
        var sql = new AtomicInteger();
        var f =
                new AgentFixture(
                        null, HolidayCalendar.NONE, QualityLookup.NONE, sql::incrementAndGet);
        var sid = f.agent.createSession(actor, "确认").id();
        f.agent.ask(sid, "GMV和期末库存是多少", actor);
        var events = f.events.after(sid, 0);
        assertThat(events)
                .extracting(SessionEvent::type)
                .contains(EventType.CLARIFICATION)
                .doesNotContain(EventType.ANSWER, EventType.PLAN_PROPOSED);
        assertThat(sql.get()).isZero();
    }
}
