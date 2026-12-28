package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.nlq.ParseOutcome.Clarify;
import io.staffos.agent.nlq.ParseOutcome.Clarify.Option;
import io.staffos.agent.nlq.Turn;
import io.staffos.agent.plan.TaskNode;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import org.junit.jupiter.api.Test;

class MetricChoicesTest {
    private final AgentFixture f = new AgentFixture();
    private final Scope user = DemoModel.steward("reviewer");

    @Test
    void changingTheMeasureDoesNotRemoveTextAfterIt() {
        // 留一个位置，让库存进入演示模型的四个默认候选。
        f.semantics.update(b -> b.removeMetric("pay_cvr"));
        for (var text :
                List.of(
                        "上周各品类验收压仓量是多少？",
                        "上周各品类验收压仓量！",
                        "上周各品类验收压仓量怎么样",
                        "上周各品类积压货款",
                        "上周验收压仓量按品类拆开",
                        "上周按品类看验收压仓量",
                        "上周各品类验收压仓量分别是多少")) {
            var query = choose(text, "期末库存");
            assertThat(query.time().range().relative()).as(text).isEqualTo("last_week");
            assertThat(query.dimensions()).extracting("dimension").containsExactly("category");
            assertThat(query.metrics()).extracting("metric").containsExactly("stock_qty");
        }
        var ranked = choose("上周华东各品类验收压仓量前3名", "期末库存");
        assertThat(ranked.limit()).isEqualTo(3);
        assertThat(ranked.filters().leaves()).extracting("value").containsExactly("华东");
        assertThat(ranked.orderBy().getFirst().desc()).isTrue();
        var compared = choose("上周各品类验收压仓量同比", "期末库存");
        assertThat(compared.time().compare()).containsExactly("yoy");
    }

    @Test
    void onlyTheMetricCanChangeInAScopedRewrite() {
        var choices =
                new MetricChoices(
                        "上月华南按渠道看核销额", f.semantics.current(user), user, f.rules, f.queries);
        assertThat(choices.replays("上月华南按渠道看GMV")).isTrue();
        assertThat(choices.replays("上月按渠道看GMV")).isFalse();
        assertThat(choices.replays("上月华南按省份看GMV")).isFalse();
        assertThat(choices.replays("上月华南按渠道看期末库存")).isFalse();
    }

    @Test
    void unresolvedConditionsAndIncompatibleUnitsDoNotLeadToAnotherMetricMenu() {
        for (String text :
                List.of("上周各渠道发货量是多少美元", "上周各渠道不含补单的发货量", "上周各渠道发货量和待核款", "上周各渠道待核款按品类拆开")) {
            var c = suggest(text, user, "GMV");
            assertThat(c.kind()).as(text).isEqualTo("revise");
            assertThat(c.options()).isEmpty();
        }
        var restricted = suggest("上周库存量是多少", DemoModel.analyst("east", "华东"), "GMV");
        assertThat(restricted.question()).doesNotContain("库存量");
        assertThat(restricted.kind()).isEqualTo("revise");
    }

    @Test
    void analysisIntentIsStillPartOfTheConfirmedQuestion() {
        f.semantics.update(b -> b.removeMetric("pay_cvr"));
        var run = confirm("为什么上周各品类验收压仓量下降", "为什么上周各品类的期末库存下降");
        var plan =
                run.stream()
                        .filter(e -> EventType.PLAN_PROPOSED.equals(e.type()))
                        .findFirst()
                        .orElseThrow()
                        .payload();
        assertThat(plan).containsEntry("skill", "anomaly-attribution");
        var nodes = ((List<?>) plan.get("nodes")).stream().map(TaskNode.class::cast).toList();
        assertThat(nodes).extracting(TaskNode::id).contains("drill:category");
        assertThat(
                        nodes.stream()
                                .filter(n -> n.id().equals("confirm"))
                                .findFirst()
                                .orElseThrow()
                                .params())
                .containsEntry("metric", "stock_qty")
                .containsEntry("range", "last_week");
    }

    private Clarify suggest(String text, Scope scope, String metric) {
        SemanticModel model = f.semantics.current(scope);
        var c = new Clarify("请选择指标", "append", text, List.of(new Option(metric, metric)));
        return OutputRequirements.metricChoices(text, c, model, scope, f.rules, f.queries);
    }

    private List<SessionEvent> confirm(String text, String name) {
        var sid = f.agent.createSession(user, "指标改问").id();
        f.agent.ask(sid, text, user, AgentService.Ask.PLAIN);
        var first = f.events.after(sid, 0);
        var prompt =
                first.stream()
                        .filter(e -> EventType.CLARIFICATION.equals(e.type()))
                        .findFirst()
                        .orElseThrow()
                        .payload();
        assertThat(prompt).as(text).containsEntry("kind", "replace");
        var options = (List<?>) prompt.get("options");
        var option =
                options.stream()
                        .map(Option.class::cast)
                        .filter(o -> o.label().contains(name))
                        .findFirst()
                        .orElseThrow();
        var choice = new Turn.Choice("replace", text, option.value(), option.label());
        f.agent.ask(sid, text, user, new AgentService.Ask(false, choice));
        var next = f.events.after(sid, first.getLast().seq());
        assertThat(next)
                .as(text)
                .extracting(SessionEvent::type)
                .doesNotContain(EventType.CLARIFICATION);
        return next;
    }

    private SemanticQuery choose(String text, String name) {
        var next = confirm(text, name);
        assertThat(next).as(text).extracting(SessionEvent::type).contains(EventType.ANSWER);
        return (SemanticQuery)
                next.stream()
                        .filter(e -> EventType.ANSWER.equals(e.type()))
                        .findFirst()
                        .orElseThrow()
                        .payload()
                        .get("query");
    }
}
