package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.TimeChoice;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 在同一会话中按服务端原样点选，防止只检查第一次出卡而遗漏无效候选。 */
class ClarificationOptionsTest {
    private static final AgentFixture F = new AgentFixture(null, AgentFixture.holidays(2025, 2026));
    private static final Scope USER = DemoModel.steward("options");

    @ParameterizedTest
    @CsvSource({"日环比,dod", "周环比,wow", "月环比,mom"})
    void missingComparePeriodRequiresOneExplicitChoice(String label, String kind) {
        String question = "华东各渠道的GMV环比";
        var c = prompt(question);
        assertThat(c.options())
                .extracting(ParseOutcome.Clarify.Option::label)
                .containsExactly("日环比", "周环比", "月环比");
        var query = pick(question, label);
        assertThat(query.time().compare()).containsExactly(kind);
        assertThat(query.dimensions()).extracting("dimension").containsExactly("channel");
        assertThat(query.filters().leaves()).extracting("value").containsExactly("华东");
    }

    @ParameterizedTest
    @CsvSource({
        "本季度GMV增速, 同比, yoy",
        "上季度订单数增速, 同比, yoy",
        "今年GMV增长率, 同比, yoy",
        "上周GMV增速, 环比, wow",
        "上月GMV增速, 环比, mom",
        "近7天GMV增速, 环比, pop"
    })
    void comparisonsAreAvailableForTheRequestedPeriod(String question, String label, String kind) {
        var options = prompt(question).options();
        if ("同比".equals(label)) {
            assertThat(options).extracting("label").containsExactly("同比");
        } else {
            assertThat(options).extracting("label").containsExactly("环比", "同比");
        }
        assertThat(pick(question, label).time().compare()).containsExactly(kind);
    }

    @ParameterizedTest
    @CsvSource({"近5个工作日, 近7天, last_n_days", "过去三个工作日, 近30天, last_n_days", "11月底, 本月, this_month"})
    void replacesTheWholeTimePhraseOnlyAfterSelection(String time, String label, String range) {
        String question = time + "华东各渠道的GMV";
        var c = prompt(question);
        assertThat(c.text()).isEqualTo(time);
        assertThat(c.question()).contains(time, "替换整个时间条件");
        assertThat(c.questions(question))
                .allSatisfy(q -> {
                    assertThat(q).endsWith("华东各渠道的GMV").doesNotContain("工作日", "月底");
                    assertThat(F.rules.parse(q, F.semantics.current(USER), USER))
                            .isInstanceOf(ParseOutcome.Understood.class);
                });
        var query = pick(question, label);
        assertThat(query.time().range().relative()).isEqualTo(range);
        assertThat(query.time().days()).isNull();
        assertThat(query.dimensions()).extracting("dimension").containsExactly("channel");
        assertThat(query.filters().leaves()).extracting("value").containsExactly("华东");
    }

    @Test
    void possibleMemberSuffixCannotBeRemovedAsASecondDate() {
        var c = prompt("上月云城二号和远景店的订单数");
        assertThat(c.kind()).isEqualTo("revise");
        assertThat(c.question()).contains("完整名称");
        assertThat(c.options()).isEmpty();
        assertThat(prompt("上月与本月的GMV").options()).hasSize(2);
    }

    @Test
    void refusesPartialFabricatedOrRepeatedTimeSlots() {
        String question = "近5个工作日华东GMV";
        assertThat(TimeChoice.permitted(question, "工作日", "近7天")).isFalse();
        assertThat(TimeChoice.permitted(question, "近5个工作日华东", "近7天")).isFalse();
        assertThat(TimeChoice.permitted(question, "近5个工作日", "近7天华南")).isFalse();
        assertThat(TimeChoice.permitted("11月底GMV", "1月底", "本月")).isFalse();
        assertThat(TimeChoice.permitted("11月底与11月底GMV", "11月底", "本月")).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"上周GMV超过订单数3倍的省份, 比较条件", "上周华东的直播和搜索的华南，合计GMV, 配对", "上周每个大区各自的GMV中，直播占几成, 分母"})
    void unresolvedConditionsCannotBeResubmittedAsMetricChoices(String question, String reason) {
        var c = prompt(question);
        assertThat(c.kind()).isEqualTo("revise");
        assertThat(c.question()).contains(reason);
        assertThat(c.options()).isEmpty();
        assertThat(c.actions(question))
                .containsExactly(new ParseOutcome.Clarify.Option("编辑原问题", question));
    }

    private ParseOutcome.Clarify prompt(String question) {
        return (ParseOutcome.Clarify) F.rules.parse(question, F.semantics.current(USER), USER);
    }

    private SemanticQuery pick(String question, String label) {
        var sid = F.agent.createSession(USER, "核对选项").id();
        F.agent.ask(sid, question, USER);
        var first = F.events.after(sid, 0);
        assertThat(first)
                .extracting(SessionEvent::type)
                .contains(EventType.CLARIFICATION)
                .doesNotContain(EventType.ANSWER);
        var body = first.get(2).payload();
        var option =
                ((List<?>) body.get("options"))
                        .stream()
                                .map(ParseOutcome.Clarify.Option.class::cast)
                                .filter(o -> o.label().equals(label))
                                .findFirst()
                                .orElseThrow();
        var choice =
                new Turn.Choice(
                        (String) body.get("kind"),
                        (String) body.get("text"),
                        option.value(),
                        option.label());
        F.agent.ask(sid, question, USER, new AgentService.Ask(false, choice));
        var next = F.events.after(sid, first.getLast().seq());
        assertThat(next)
                .extracting(SessionEvent::type)
                .containsOnlyOnce(EventType.ANSWER)
                .doesNotContain(EventType.CLARIFICATION);
        return (SemanticQuery) next.get(2).payload().get("query");
    }
}
