package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.agent.nlq.MemberRequirements;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import org.junit.jupiter.api.Test;

class MemberRequirementsTest {
    private static final AgentFixture F = new AgentFixture();
    private static final SemanticModel MODEL = DemoModel.load(AgentFixture.ANCHOR);

    private SemanticQuery query(FilterNode filter) {
        return new SemanticQuery(
                SemanticQuery.VERSION,
                "ds_trade",
                List.of(SemanticQuery.MetricRef.of("gmv")),
                List.of(),
                List.of(),
                filter,
                null,
                null,
                List.of(),
                null,
                null);
    }

    @Test
    void checkAuthorizedMembersAndNotJustLength() {
        var selected = FilterNode.leaf("area", "in", List.of("华南", "华东"));
        var q = query(selected);
        for (var valid :
                List.of(
                        "上周只看华东和华南这两个大区的GMV",
                        "三月前两天华东与华南这两个大区的成交额",
                        "上月最后4天华东和华南两个大区的GMV",
                        "华南、华东合为一组，两项合计有多少元GMV",
                        "华东和华南两处大区的GMV",
                        "按GMV取前三个大区",
                        "上周华东与华南各自的订单数")) {
            assertThat(MemberRequirements.conflicts(valid, q, MODEL)).as(valid).isFalse();
        }
        for (var invalid :
                List.of(
                        "华东和华南这三个大区的GMV",
                        "华北，华东，华南这两个大区的GMV",
                        "新华东和华南这两个大区的GMV",
                        "华东、华东两个大区的GMV",
                        "华北与华南这两处大区的GMV",
                        "华东与华南合为一组，四个合计有多少元GMV",
                        "华东和华南这两个渠道的GMV",
                        "排除华东与华南这两个大区的GMV")) {
            assertThat(MemberRequirements.conflicts(invalid, q, MODEL)).as(invalid).isTrue();
        }
        var text = "华东与华南这两个大区的GMV";
        assertThat(
                        MemberRequirements.conflicts(
                                text,
                                query(
                                        FilterNode.or(
                                                List.of(
                                                        selected,
                                                        FilterNode.leaf("channel", "eq", "直播")))),
                                MODEL))
                .isTrue();
        assertThat(
                        MemberRequirements.conflicts(
                                text, query(FilterNode.leaf("area", "eq", "华南")), MODEL))
                .isTrue();
    }

    @Test
    void noExecutionForAnInconsistentList() {
        var owner = DemoModel.steward("lists");
        for (String text : List.of("上月只算华东和华南这三个大区的GMV", "上周只看直播和搜索这四个渠道的订单数")) {
            String sid = F.agent.createSession(owner, "范围检查").id();
            F.agent.ask(sid, text, owner);
            assertThat(F.events.after(sid, 0).stream().map(e -> e.type()).toList())
                    .as(text)
                    .contains(EventType.CLARIFICATION)
                    .doesNotContain(EventType.ANSWER);
        }
    }
}
