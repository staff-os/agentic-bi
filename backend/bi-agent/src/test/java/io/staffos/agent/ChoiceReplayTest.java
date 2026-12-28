package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.Turn;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.time.HolidayCalendar;
import io.staffos.semantic.model.Dimension;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class ChoiceReplayTest {
    private final AtomicInteger executions = new AtomicInteger();
    private final AgentFixture f =
            new AgentFixture(
                    null,
                    HolidayCalendar.NONE,
                    (actor, targets, version) -> {
                        executions.incrementAndGet();
                        return null;
                    });
    private final io.staffos.common.Scope user = DemoModel.steward("reviewer");

    @Test
    void choosingAnotherVisibleDatasetMustRespectTheCurrentPinnedScope() {
        String question = "上周的成交额";
        var choice = new Turn.Choice("dataset", question, "ds_trade", "交易渠道日汇总");
        var id = f.agent.createSession(user, "切换限定范围").id();
        f.agent.ask(
                id, question, user, new AgentService.Ask(false, choice, List.of("ds_inventory")));
        assertThat(executions.get()).isZero();
        assertThat(f.events.after(id, 0))
                .extracting(SessionEvent::type)
                .contains(EventType.CLARIFICATION)
                .doesNotContain(EventType.ANSWER);

        for (List<String> pins :
                List.of(
                        List.<String>of(),
                        List.of("ds_trade"),
                        List.of("ds_inventory", "ds_trade"))) {
            String allowed = f.agent.createSession(user, "重新限定").id();
            f.agent.ask(allowed, question, user, new AgentService.Ask(false, choice, pins));
            assertThat(f.events.after(allowed, 0))
                    .extracting(SessionEvent::type)
                    .contains(EventType.ANSWER);
        }
    }

    @Test
    void aClientSuppliedPartialChoiceCannotEraseARecognizedFilter() {
        for (String span : List.of("华南的成交额", "华南成交额", "直播渠道的订单数")) {
            var id = f.agent.createSession(user, "局部替换").id();
            String metric = span.endsWith("订单数") ? "订单数" : "成交额";
            var replacement = new Turn.Choice("replace", span, metric, metric);
            f.agent.ask(id, "上周" + span, user, new AgentService.Ask(false, replacement));
            assertThat(executions.get()).as(span).isZero();
            assertThat(f.events.after(id, 0))
                    .extracting(SessionEvent::type)
                    .contains(EventType.CLARIFICATION)
                    .doesNotContain(EventType.ANSWER);
        }
    }

    @Test
    void aClientCannotInvokeAnOlderOrFabricatedFullRewrite() {
        var original = "昨天只看华南且已核实的成交额";
        var option = "昨天成交额";
        for (String mode : List.of("missing", "revise", "replace")) {
            var id = f.agent.createSession(user, "检查过期选项").id();
            if (!"missing".equals(mode)) {
                f.events.append(id, EventType.USER_MESSAGE, Map.of("text", original));
                f.events.append(
                        id,
                        EventType.CLARIFICATION,
                        Map.of(
                                "original",
                                original,
                                "text",
                                original,
                                "kind",
                                mode,
                                "options",
                                List.of(new ParseOutcome.Clarify.Option(option, option))));
            }
            int before = executions.get();
            long seq = f.events.after(id, 0).size();
            f.agent.ask(
                    id,
                    original,
                    user,
                    new AgentService.Ask(
                            false, new Turn.Choice("replace", original, option, option)));
            var events = f.events.after(id, seq);
            assertThat(executions.get()).isEqualTo(before);
            assertThat(events)
                    .extracting(SessionEvent::type)
                    .containsExactly("user_message", "clarification", "turn_done");
            assertThat(events.get(1).payload()).containsEntry("kind", "revise");
        }
    }

    @Test
    void membersBeginningWithPositionWordsDoNotMeanRank() {
        var store = new JdbcTemplate(f.warehouse);
        store.update("UPDATE fct_trade_di SET channel=? WHERE channel=?", "前台", "搜索");
        store.update("UPDATE fct_trade_di SET channel=? WHERE channel=?", "后勤", "直播");
        var column = f.semantics.current(user).dimension("channel").orElseThrow();
        f.semantics.update(b ->
                b.putDimension(
                        new Dimension(
                                column.key(),
                                column.name(),
                                List.of(),
                                column.domain(),
                                column.type(),
                                column.parent(),
                                List.of())));
        var how = new AgentService.Ask(false, null, List.of("ds_trade"));
        for (String member : List.of("前台", "后勤")) {
            var id = f.agent.createSession(user, "范围").id();
            f.agent.ask(id, "上周华东的退款金额", user, how);
            long before = f.events.after(id, 0).getLast().seq();
            f.agent.ask(id, "只统计" + member, user, how);
            var latest = f.events.after(id, before);
            assertThat(latest).extracting(SessionEvent::type).contains(EventType.ANSWER);
            var q = (SemanticQuery) latest.get(2).payload().get("query");
            assertThat(q.filters().leaves())
                    .extracting("value")
                    .containsExactlyInAnyOrder(member, "华东");
            assertThat(q.limit()).isNull();
            assertThat(q.orderBy()).isEmpty();
        }
        assertThat(EditRanking.position("第一名")).isTrue();
        assertThat(EditRanking.position("前两名")).isTrue();
    }
}
