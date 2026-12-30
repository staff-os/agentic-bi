package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.nlq.Alternatives;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Questions whose metrics and dimensions cannot be combined: the reason and what to ask instead.
 */
class AlternativesTest {
    private static final AgentFixture F = new AgentFixture();
    private final RuleBasedQuestionParser parser =
            new RuleBasedQuestionParser(() -> AgentFixture.ANCHOR);
    private final Alternatives alternatives = new Alternatives(parser);
    private final Scope sam = DemoModel.steward("sam");
    private final SemanticModel model = F.semantics.current();

    private Alternatives.Advice advise(String question) {
        var u = (ParseOutcome.Understood) parser.parse(question, model, sam);
        return advise(u.query(), u.frame(), model);
    }

    private Alternatives.Advice advise(SemanticQuery query, QuestionFrame frame, SemanticModel m) {
        return alternatives.advise(query, frame, m, m, sam, f -> answerable(f, m));
    }

    private boolean answerable(QuestionFrame f, SemanticModel m) {
        try {
            F.queries.compile(f.toQuery(), m, sam);
            return true;
        } catch (BiException e) {
            return false;
        }
    }

    private List<SessionEvent> turn(String sid, String message, AgentService.Ask how) {
        long before = F.events.after(sid, 0).size();
        F.agent.ask(sid, message, sam, how);
        return F.events.after(sid, before);
    }

    private static Map<String, Object> payload(List<SessionEvent> events, String type) {
        return events.stream()
                .filter(e -> e.type().equals(type))
                .findFirst()
                .orElseThrow(() -> new AssertionError(type + " missing in " + events))
                .payload();
    }

    private static List<String> options(Map<String, Object> clarification) {
        List<String> out = new java.util.ArrayList<>();
        if (clarification.get("options") instanceof List<?> raw) {
            raw.forEach(o -> out.add(((ParseOutcome.Clarify.Option) o).value()));
        }
        return out;
    }

    @Test
    void aSplitOnlySomeMetricsHaveOffersASharedSplitAndSeparateQuestions() {
        var advice = advise("上周各渠道的GMV和期末库存");
        var sid = F.agent.createSession(sam, "跨指标维度澄清").id();
        var messages = turn(sid, "上周各渠道的GMV和期末库存", AgentService.Ask.PLAIN);
        assertThat(options(payload(messages, EventType.CLARIFICATION)))
                .containsExactlyElementsOf(advice.questions());
        assertThat(advice.reason()).isEqualTo("「期末库存」没有「渠道」维度");
        assertThat(advice.questions()).containsExactly("上周按大区的期末库存和GMV", "上周按渠道的GMV", "上周的期末库存");
    }

    @Test
    void aSplitNoMetricHasOffersOtherSplitsAndTheTotal() {
        var advice = advise("上周各渠道期末库存前3名");
        assertThat(advice.reason()).isEqualTo("「期末库存」没有「渠道」维度");
        assertThat(advice.questions()).containsExactly("上周按大区的期末库存前3名", "上周按品类的期末库存前3名", "上周的期末库存");
    }

    @Test
    void aMissingLevelIsReplacedByTheLevelAboveIt() {
        assertThat(advise("上周各省份期末库存").questions()).first().isEqualTo("上周按大区的期末库存");
    }

    @Test
    void anUnsupportedFilterIsOnlyDroppedInAQuestionThatSaysSo() {
        var advice = advise("上周直播的GMV和期末库存");
        assertThat(advice.reason()).isEqualTo("「期末库存」没有「渠道」维度");
        assertThat(advice.questions()).containsExactly("上周的期末库存和GMV", "上周直播的GMV", "上周的期末库存");
    }

    @Test
    void metricsMissingDifferentDimensionsAreEachExplained() {
        var frame =
                new QuestionFrame(
                        List.of("gmv", "stock_qty"),
                        List.of("channel", "category"),
                        Map.of(),
                        Map.of(),
                        List.of(),
                        null,
                        "last_week",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        List.of(),
                        io.staffos.agent.nlq.Extra.NONE);
        var advice = advise(frame.toQuery(), frame, model);
        assertThat(advice.reason()).isEqualTo("「GMV」没有「品类」维度，「期末库存」没有「渠道」维度");
        assertThat(advice.questions()).containsExactly("上周按大区的GMV和期末库存", "上周按渠道的GMV", "上周按品类的期末库存");
    }

    @Test
    void metricsOfDifferentDataSourcesAreAskedSeparately() {
        Dataset d = model.dataset("ds_inventory").orElseThrow();
        Dataset moved =
                new Dataset(
                        d.key(),
                        d.name(),
                        d.domain(),
                        d.type(),
                        d.grain(),
                        "other",
                        d.baseTable(),
                        d.baseAlias(),
                        d.joins(),
                        d.timeField(),
                        d.freshnessSla(),
                        d.fields(),
                        d.baseSql(),
                        null,
                        List.of());
        SemanticModel split = model.toBuilder().putDataset(moved).build();
        var u = (ParseOutcome.Understood) parser.parse("上周各大区的GMV和期末库存", split, sam);
        // 编译器拒绝跨数据源查询，单个指标可以查询。
        var advice =
                alternatives.advise(
                        u.query(), u.frame(), split, split, sam, f -> f.metrics().size() == 1);
        assertThat(advice.reason()).isEqualTo("「期末库存」「GMV」来自不同的数据源，不能放在一次查询里");
        assertThat(advice.questions()).containsExactly("上周按大区的期末库存", "上周按大区的GMV");
    }

    @Test
    void conditionsAQuestionCannotSayAreNotSilentlyDropped() {
        var frame = ((ParseOutcome.Understood) parser.parse("各渠道期末库存", model, sam)).frame();
        SemanticQuery q = frame.toQuery();
        var fixed =
                new TimeSpec(
                        null,
                        null,
                        TimeSpec.TimeRange.absolute(
                                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 9)),
                        List.of(),
                        null,
                        null);
        var absolute =
                new SemanticQuery(
                        q.version(),
                        q.dataset(),
                        q.metrics(),
                        q.derived(),
                        q.dimensions(),
                        q.filters(),
                        q.having(),
                        fixed,
                        q.orderBy(),
                        q.limit(),
                        q.options());
        var advice = advise(absolute, frame, model);
        assertThat(advice.questions()).isEmpty();
        assertThat(advice.reason()).isEqualTo("「期末库存」没有「渠道」维度");
    }

    @Test
    void pickingAnOptionAnswersIt() {
        String sid = F.agent.createSession(sam, "问数").id();
        // 上文不影响改问，选项本身是完整的问题。
        turn(sid, "上周华南的订单数", AgentService.Ask.PLAIN);
        String asked = "上周各渠道的GMV和期末库存";
        List<SessionEvent> events = turn(sid, asked, AgentService.Ask.PLAIN);
        assertThat(events).noneMatch(e -> e.type().equals(EventType.ERROR));
        Map<String, Object> clarify = payload(events, EventType.CLARIFICATION);
        assertThat(clarify)
                .containsEntry("kind", "replace")
                .containsEntry("original", asked)
                .containsEntry("question", "「期末库存」没有「渠道」维度，可以改为：");
        assertThat(options(clarify)).hasSize(3);
        for (String option : options(clarify)) {
            var choice = new Turn.Choice("replace", asked, option, option);
            var picked = turn(sid, asked, new AgentService.Ask(false, choice));
            assertThat(payload(picked, EventType.ANSWER)).containsEntry("standalone", option);
        }
    }

    @Test
    void aFollowUpThatCannotBeCombinedIsClarifiedToo() {
        String sid = F.agent.createSession(sam, "问数").id();
        turn(sid, "上周各大区期末库存", AgentService.Ask.PLAIN);
        var clarify = payload(turn(sid, "按渠道拆开", AgentService.Ask.PLAIN), EventType.CLARIFICATION);
        assertThat(options(clarify)).containsExactly("上周按大区的期末库存", "上周按品类的期末库存", "上周的期末库存");
    }

    @Test
    void aLimitedDatasetWithoutTheDimensionOffersItsOwn() {
        String sid = F.agent.createSession(sam, "问数").id();
        var how = new AgentService.Ask(false, null, List.of("ds_inventory"));
        var clarify = payload(turn(sid, "上周各渠道期末库存", how), EventType.CLARIFICATION);
        assertThat(clarify).containsEntry("question", "「期末库存」没有「渠道」维度，可以改为：");
        assertThat(options(clarify)).containsExactly("上周按大区的期末库存", "上周按品类的期末库存", "上周的期末库存");
    }
}
