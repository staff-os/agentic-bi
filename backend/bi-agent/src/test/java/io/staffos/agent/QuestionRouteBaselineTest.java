package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionParser;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.time.HolidayCalendar;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 旧链路的调用基线。事件、实际访问业务库、交付结果（含缓存命中）分别核对。 */
class QuestionRouteBaselineTest {
    private final Scope actor = DemoModel.steward("alice");
    private final Parser parser = new Parser();
    private int reads;
    private int results;
    private final AgentFixture fixture =
            new AgentFixture(
                    parser,
                    HolidayCalendar.NONE,
                    (who, targets, version) -> {
                        results++;
                        return null;
                    },
                    () -> reads++);
    private final String id = fixture.agent.createSession(actor, "入口基线").id();

    private List<String> ask(String text, String... datasets) {
        var events = fixture.events;
        long before = events.after(id, 0).size();
        fixture.agent.ask(id, text, actor, new AgentService.Ask(false, null, List.of(datasets)));
        return events.after(id, before).stream().map(SessionEvent::type).toList();
    }

    private void calls(int tables, int ordinary, int sql, int delivered) {
        assertThat(parser.tables).as("单表入口").isEqualTo(tables);
        assertThat(parser.ordinary).as("普通解析").isEqualTo(ordinary);
        assertThat(reads).as("业务库访问").isEqualTo(sql);
        assertThat(results).as("结果交付").isEqualTo(delivered);
    }

    @Test
    void conversationAndRefusalDoNotReadEvenAfterAWarmQuery() {
        assertThat(ask("上周GMV")).containsExactly("user_message", "intent", "answer", "turn_done");
        calls(0, 1, 1, 1);
        for (var text : List.of("只解释GMV口径，不要查上周的数据", "不要查上周GMV", "有哪些数据集", "怎么使用", "你好")) {
            assertThat(ask(text, "ds_trade"))
                    .as(text)
                    .containsExactly("user_message", "intent", "dialogue", "turn_done");
            calls(0, 1, 1, 1);
        }
    }

    @Test
    void mixedRequestEndsOnceAndCacheHitStillCountsAsDelivery() {
        String text = "解释一下 GMV 的口径，再看看最近一个月的趋势";
        for (int i = 1; i <= 2; i++) {
            assertThat(ask(text))
                    .containsExactly("user_message", "intent", "dialogue", "answer", "turn_done");
            calls(0, i, 1, i);
        }
    }

    @Test
    void pinnedTableMayAnswerBeforeOrdinaryParsing() {
        parser.answerTable = true;
        assertThat(ask("上周GMV", "ds_trade"))
                .containsExactly("user_message", "intent", "answer", "turn_done");
        calls(1, 0, 1, 1);
    }

    @Test
    void emptyTableCandidateFallsBackExactlyOnce() {
        assertThat(ask("上周GMV", "ds_trade"))
                .containsExactly("user_message", "intent", "answer", "turn_done");
        calls(1, 1, 1, 1);
    }

    @Test
    void goalHandlerOwnsItsTurnWithoutDispatchingAnotherQuery() {
        // 此处只检查已接管的目标入口，真实目标权限与进度计算由应用层测试覆盖。
        fixture.agent.goals((session, text, scope, datasets, events) -> {
            assertThat(text).isEqualTo("上月目标进度");
            assertThat(datasets).containsExactly("ds_trade");
            events.append(session, EventType.GOAL_PROGRESS, Map.of("goalRef", "ref"));
            events.append(session, EventType.TURN_DONE, Map.of());
            return true;
        });
        assertThat(ask("上月目标进度", "ds_trade"))
                .containsExactly("user_message", "goal_progress", "turn_done");
        calls(0, 0, 0, 0);
    }

    @Test
    void projectionEditUsesOriginalQueryAndUnknownGroupingStopsBeforeExecution() {
        SemanticQuery base =
                fixture.queries
                        .parser()
                        .parse(
                                """
                                {"version":"semq/v1","dataset":"ds_trade","metrics":[
                                  {"metric":"gmv","projection":{"operation":"subset","field":"channel","value":"推荐"}},
                                  "gmv"],"derived":[{"name":"fraction","expr":"ratio(projected_measure, gmv)"}],
                                  "time":{"range":"last_week"}}
                                """);
        var result = fixture.queries.execute(base, actor);
        fixture.events.append(id, EventType.ANSWER, Map.of("query", base, "result", result));
        calls(0, 0, 1, 1);
        assertThat(ask("上月呢")).containsExactly("user_message", "intent", "answer", "turn_done");
        calls(0, 0, 2, 2);
        assertThat(ask("按未知对象分组"))
                .containsExactly("user_message", "intent", "clarification", "turn_done");
        calls(0, 0, 2, 2);
    }

    private static final class Parser implements QuestionParser {
        private final RuleBasedQuestionParser rules =
                new RuleBasedQuestionParser(() -> AgentFixture.ANCHOR);
        private boolean answerTable;
        private int tables;
        private int ordinary;

        @Override
        public Optional<ParseOutcome> table(
                String text, SemanticModel model, Scope scope, String dataset, String modelId) {
            tables++;
            return answerTable ? Optional.of(rules.parse(text, model, scope)) : Optional.empty();
        }

        @Override
        public ParseOutcome parse(String question, SemanticModel model, Scope scope) {
            ordinary++;
            return rules.parse(question, model, scope);
        }
    }
}
