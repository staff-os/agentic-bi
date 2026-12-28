package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 多处歧义必须按会话中真实展示的选项逐个确认，不能仅用最终改写后的句子做测试。 */
class MultiChoiceReplayTest {
    private final AgentFixture f = new AgentFixture();
    private final Scope user = DemoModel.steward("picker");
    private final String id = f.agent.createSession(user, "多次点选").id();

    private void aliases() {
        var model = f.semantics.current(user);
        f.semantics.update(b ->
                b.putDimension(
                        model.dimension("channel")
                                .orElseThrow()
                                .withValueAlias("直播", "华东")
                                .withValueAlias("搜索", "华南")));
    }

    private SessionEvent send(String text, AgentService.Ask how) {
        int seen = f.events.after(id, 0).size();
        f.agent.ask(id, text, user, how);
        var replies =
                f.events.after(id, seen).stream()
                        .filter(e ->
                                List.of(EventType.ANSWER, EventType.ERROR, EventType.CLARIFICATION)
                                        .contains(e.type()))
                        .toList();
        assertThat(replies).hasSize(1);
        return replies.getFirst();
    }

    private Turn.Choice option(SessionEvent event, String value) {
        assertThat(event.type()).isEqualTo(EventType.CLARIFICATION);
        var body = event.payload();
        var options = (List<?>) body.get("options");
        var selected =
                options.stream()
                        .map(ParseOutcome.Clarify.Option.class::cast)
                        .filter(o -> value.equals(o.value()))
                        .findFirst()
                        .orElseThrow();
        return new Turn.Choice(
                (String) body.get("kind"), (String) body.get("text"), value, selected.label());
    }

    private SessionEvent pick(SessionEvent event, String value, String... pins) {
        return send(
                (String) event.payload().get("original"),
                new AgentService.Ask(false, option(event, value), List.of(pins)));
    }

    private SemanticQuery query(SessionEvent event) {
        assertThat(event.type()).as(event.payload().toString()).isEqualTo(EventType.ANSWER);
        return (SemanticQuery) event.payload().get("query");
    }

    @Test
    void aNewPeriodAndUnknownMeasureCannotSilentlyUseThePreviousQuery() {
        f.semantics.update(b -> b.removeMetric("pay_cvr"));
        query(send("昨天各渠道成交额", AgentService.Ask.PLAIN));
        var prompt = send("上周各品类积压货款是多少", AgentService.Ask.PLAIN);
        var result = query(pick(prompt, "上周各品类的期末库存"));
        assertThat(result.time().range().relative()).isEqualTo("last_week");
        assertThat(result.dimensions()).extracting("dimension").containsExactly("category");
        assertThat(result.metrics()).extracting("metric").containsExactly("stock_qty");
    }

    @Test
    void aFallbackSplitExplicitlyStatesItsMetricDateAndFilter() {
        query(send("上周华南的GMV", AgentService.Ask.PLAIN));
        var first = send("那利润呢", AgentService.Ask.PLAIN);
        var result = query(pick(first, "上周华南按渠道的GMV"));
        assertThat(result.metrics()).extracting("metric").containsExactly("gmv");
        assertThat(result.dimensions()).extracting("dimension").containsExactly("channel");
        assertThat(result.filters().leaves()).extracting("value").containsExactly("华南");
    }

    @Test
    void selectionCannotAttachToALaterAnswer() {
        aliases();
        query(send("上周各渠道成交额", AgentService.Ask.PLAIN));
        var first = send("那华东呢", AgentService.Ask.PLAIN);
        query(send("昨天的订单数", new AgentService.Ask(true, null)));
        var stopped = pick(first, "area");
        assertThat(stopped.payload()).containsEntry("kind", "revise");
    }

    @Test
    void aRepeatedFragmentCannotRewriteTheConfirmedMetric() {
        var original = "上月各类入库的入库单·数量";
        var option = new ParseOutcome.Clarify.Option("物品名称", "物品名称");
        var offered = new ParseOutcome.Clarify("请选择分组", "replace", "入库", List.of(option));
        var checked =
                ClarificationOptions.allowed(
                        original, offered, f.semantics.current(user), user, f.queries);
        assertThat(checked.kind()).isEqualTo("revise");
        assertThat(checked.options()).isEmpty();
        f.events.append(id, EventType.USER_MESSAGE, java.util.Map.of("text", original));
        f.events.append(
                id,
                EventType.CLARIFICATION,
                java.util.Map.of(
                        "original",
                        original,
                        "text",
                        offered.text(),
                        "kind",
                        offered.kind(),
                        "options",
                        offered.options()));
        var old = new Turn.Choice("replace", offered.text(), option.value(), option.label());
        var stopped = send(original, new AgentService.Ask(false, old));
        assertThat(stopped.payload()).containsEntry("kind", "revise");
        assertThat(f.events.after(id, 0))
                .extracting(SessionEvent::type)
                .doesNotContain(EventType.ANSWER);
    }

    @Test
    void choosingTheOriginalMetricNameDisambiguatesItFromAnotherMetricsAlias() {
        var orders = f.semantics.current(user).metric("order_cnt").orElseThrow();
        f.semantics.update(b -> b.putMetric(orders.withSynonym("GMV")));
        var first = send("上周GMV", AgentService.Ask.PLAIN);
        assertThat(query(pick(first, "GMV")).metrics()).extracting("metric").containsExactly("gmv");
        var lowerCase = send("昨天gmv", new AgentService.Ask(true, null));
        assertThat(query(pick(lowerCase, "订单数")).metrics())
                .extracting("metric")
                .containsExactly("order_cnt");
    }

    @Test
    void twoAmbiguousValuesKeepBothBindingsInThePinnedScope() {
        aliases();
        var first = send("上周华东和华南的成交额", new AgentService.Ask(false, null, List.of("ds_trade")));
        var second = pick(first, "area", "ds_trade");
        assertThat(second.payload().get("text")).isNotEqualTo(first.payload().get("text"));
        var answer = query(pick(second, "channel", "ds_trade"));
        var area = first.payload().get("text");
        assertThat(answer.filters().leaves())
                .extracting("value")
                .containsExactlyInAnyOrder(area, "华东".equals(area) ? "搜索" : "直播");
        assertThat(answer.time().range().relative()).isEqualTo("last_week");
    }

    @Test
    void twoAmbiguousValuesCanBothUseTheSameDimension() {
        aliases();
        var first = send("上周华东和华南的成交额", AgentService.Ask.PLAIN);
        var second = pick(first, "area");
        assertThat(second.payload().get("text")).isNotEqualTo(first.payload().get("text"));
        var answer = query(pick(second, "area"));
        assertThat(answer.filters().field()).isEqualTo("area");
        assertThat(answer.filters().value()).isEqualTo(List.of("华东", "华南"));
        assertThat(answer.time().range().relative()).isEqualTo("last_week");
    }

    @Test
    void choosingAValueInAFollowUpPreservesTheAnsweredQuestion() {
        aliases();
        query(send("上周各渠道成交额", AgentService.Ask.PLAIN));
        var prompt = send("那华东呢", AgentService.Ask.PLAIN);
        var answer = query(pick(prompt, "area"));
        assertThat(answer.metrics()).extracting("metric").containsExactly("gmv");
        assertThat(answer.dimensions()).extracting("dimension").containsExactly("channel");
        assertThat(answer.filters().field()).isEqualTo("area");
        assertThat(answer.filters().value()).isEqualTo("华东");
        assertThat(answer.time().range().relative()).isEqualTo("last_week");
    }

    @Test
    void comparisonDoesNotForgetThePreviouslyConfirmedDimension() {
        aliases();
        var first = send("上周华东的成交额增速", AgentService.Ask.PLAIN);
        var second = pick(first, "area");
        var answer = query(pick(second, "环比"));
        assertThat(answer.time().compare()).containsExactly("wow");
        assertThat(answer.filters().leaves()).extracting("value").containsExactly("华东");
    }

    @Test
    void clientCannotInjectPriorSelectionsOrChangeTheOfferedValue() {
        aliases();
        var first = send("上周华东和华南的成交额", AgentService.Ask.PLAIN);
        var offered = option(first, "area");
        String other = "华东".equals(offered.text()) ? "华南" : "华东";
        var supplied =
                new Turn.Choice(
                        "value",
                        offered.text(),
                        "area",
                        offered.label(),
                        List.of(new Turn.Choice("value", other, "channel", "渠道")));
        var second =
                send(
                        (String) first.payload().get("original"),
                        new AgentService.Ask(false, supplied));
        assertThat(second.payload()).containsEntry("text", other).containsEntry("kind", "value");
        var forged = new Turn.Choice("value", other, "province", "省份");
        var refused =
                send(
                        (String) second.payload().get("original"),
                        new AgentService.Ask(false, forged));
        assertThat(refused.payload()).containsEntry("kind", "revise");
        assertThat(f.events.after(id, 0))
                .extracting(SessionEvent::type)
                .doesNotContain(EventType.ANSWER);
    }

    @Test
    void theOnlyRemainingValueCannotOverrideAConfirmedDimension() {
        var old = new Turn.Choice("value", "华东", "channel", "渠道");
        var parsed =
                f.rules.parse("上周华东的成交额", f.semantics.current(user), user, new Turn(null, old));
        assertThat(parsed)
                .isInstanceOfSatisfying(
                        ParseOutcome.Clarify.class, c -> assertThat(c.kind()).isEqualTo("revise"));
    }

    @Test
    void aRoleChangeInvalidatesAnOfferedReplacement() {
        var orders = f.semantics.current(user).metric("order_cnt").orElseThrow();
        f.semantics.update(b -> b.putMetric(orders.withSynonym("GMV")));
        var first = send("上周GMV", AgentService.Ask.PLAIN);
        var changed = DemoModel.analyst(user.userId(), "华东");
        f.agent.ask(id, "上周GMV", changed, new AgentService.Ask(false, option(first, "订单数")));
        var next = f.events.after(id, first.seq() + 1);
        assertThat(next)
                .extracting(SessionEvent::type)
                .contains(EventType.CLARIFICATION)
                .doesNotContain(EventType.ANSWER);
        assertThat(
                        next.stream()
                                .filter(e -> EventType.CLARIFICATION.equals(e.type()))
                                .findFirst()
                                .orElseThrow()
                                .payload())
                .containsEntry("kind", "revise");
    }

    @Test
    void legacyValueMustStillBeOfferedInCurrentScope() {
        aliases();
        var valid = new Turn.Choice("value", "华东", "area", "大区");
        var answer = query(send("上周华东的成交额", new AgentService.Ask(false, valid)));
        assertThat(answer.filters().leaves()).extracting("value").containsExactly("华东");
        var forged = new Turn.Choice("value", "华东", "channel", "大区");
        var rejected = send("昨天华东的成交额", new AgentService.Ask(false, forged));
        assertThat(rejected.payload()).containsEntry("kind", "revise");
    }

    @Test
    void changedScopeOrVersionInvalidatesEvenTheFirstChoice() {
        aliases();
        var first = send("上周华东的成交额", AgentService.Ask.PLAIN);
        assertThat(pick(first, "area", "ds_trade").payload()).containsEntry("kind", "revise");
        var next = send("昨天华东的成交额", new AgentService.Ask(true, null));
        f.semantics.update(b -> b);
        assertThat(pick(next, "area").payload()).containsEntry("kind", "revise");
        assertThat(f.events.after(id, 0))
                .extracting(SessionEvent::type)
                .doesNotContain(EventType.ANSWER);
    }

    @Test
    void changingTheCatalogInvalidatesTheAccumulatedBindings() {
        aliases();
        var first = send("上周华东和华南的成交额", AgentService.Ask.PLAIN);
        var second = pick(first, "area");
        f.semantics.update(b -> b);
        assertThat(pick(second, "channel").payload()).containsEntry("kind", "revise");
        assertThat(f.events.after(id, 0))
                .extracting(SessionEvent::type)
                .doesNotContain(EventType.ANSWER);
    }
}
