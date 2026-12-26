package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProjectionTurnTest {
    private static final AgentFixture F = new AgentFixture();

    @Test
    void changesOneSlotButKeepsTheProjectionAndItsDenominator() {
        var scope = DemoModel.steward("sam");
        var sid = F.agent.createSession(scope, "投影追问").id();
        var q =
                F.queries
                        .parser()
                        .parse(
                                ("{'version':'semq/v1','dataset':'ds_trade','metrics':[{'metric':'gmv','projection':{'operation':'subset','field':'channel','value':'推荐'}},'gmv'],'derived':[{'name':'fraction','expr':'ratio(projected_measure,"
                                     + " gmv)'}],'time':{'range':'last_week'}}")
                                        .replace("'", "\""));
        var result = F.queries.execute(q, scope);
        var first =
                F.events.append(
                        sid,
                        EventType.ANSWER,
                        Map.of("query", q, "result", result, "understood", List.of("计算：渠道占比")));
        F.agent.ask(sid, "上月呢", scope);
        var changed = F.events.after(sid, first.seq());
        assertThat(changed)
                .extracting(e -> e.type())
                .containsExactly(
                        EventType.USER_MESSAGE,
                        EventType.INTENT,
                        EventType.ANSWER,
                        EventType.TURN_DONE);
        var next = (SemanticQuery) changed.get(2).payload().get("query");
        assertThat(next.metrics()).isEqualTo(q.metrics());
        assertThat(next.derived()).isEqualTo(q.derived());
        assertThat(next.time().range().relative()).isEqualTo("last_month");
        F.agent.ask(sid, "按大区分组", scope);
        var grouped = F.events.after(sid, changed.getLast().seq());
        var split = (SemanticQuery) grouped.get(2).payload().get("query");
        assertThat(split.dimensions().getFirst().dimension()).isEqualTo("area");
        assertThat(split.metrics()).isEqualTo(q.metrics());
        assertThat(split.time()).isEqualTo(next.time());
        F.agent.ask(sid, "按未知对象分组", scope);
        assertThat(F.events.after(sid, grouped.getLast().seq()))
                .extracting(e -> e.type())
                .contains(EventType.CLARIFICATION)
                .doesNotContain(EventType.ANSWER);
    }
}
