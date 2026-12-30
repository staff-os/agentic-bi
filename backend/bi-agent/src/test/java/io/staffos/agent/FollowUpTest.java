package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEvent;
import io.staffos.agent.nlq.FrameText;
import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Suggestions;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.result.QueryResult;
import io.staffos.query.time.ResolvedTime;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class FollowUpTest {
    private static final AgentFixture F = new AgentFixture();
    private final RuleBasedQuestionParser parser =
            new RuleBasedQuestionParser(() -> AgentFixture.ANCHOR);
    private final Scope sam = DemoModel.steward("sam");
    private final SemanticModel model = F.semantics.current();

    private ParseOutcome.Understood understood(ParseOutcome o) {
        assertThat(o).isInstanceOf(ParseOutcome.Understood.class);
        return (ParseOutcome.Understood) o;
    }

    private QuestionFrame ask(String q) {
        return understood(parser.parse(q, model, sam)).frame();
    }

    private ParseOutcome.Understood then(QuestionFrame previous, String q) {
        return understood(parser.parse(q, model, sam, new Turn(previous, null)));
    }

    @Test
    void explicitMemberRestrictionKeepsTheGroupingColumn() {
        var grouped = ask("上周各渠道GMV");
        var filtered = then(grouped, "只看直播").frame();
        assertThat(filtered.filters()).containsEntry("channel", List.of("直播"));
        assertThat(filtered.dimensions()).containsExactly("channel");
        assertThat(then(filtered, "不按渠道拆分").frame().dimensions()).isEmpty();
    }

    @Test
    void aFollowUpKeepsWhatItDoesNotMention() {
        QuestionFrame byArea = ask("上周各大区GMV");
        ParseOutcome.Understood south = then(byArea, "那华南呢");
        assertThat(south.frame().metrics()).containsExactly("gmv");
        assertThat(south.frame().filters()).isEqualTo(Map.of("area", List.of("华南")));
        assertThat(south.frame().dimensions()).isEmpty();
        assertThat(south.frame().range()).isEqualTo("last_week");
        ParseOutcome.FollowUp f = south.followUp();
        assertThat(f).isNotNull();
        assertThat(f.inherited()).containsExactly("GMV", "上周");
        assertThat(f.changed()).containsExactly("大区：华南");
        assertThat(f.removed()).containsExactly("按大区拆分");

        QuestionFrame orders = then(south.frame(), "换成订单数").frame();
        assertThat(orders.metrics()).containsExactly("order_cnt");
        assertThat(orders.filters()).isEqualTo(Map.of("area", List.of("华南")));

        QuestionFrame byChannel = then(orders, "按渠道拆开").frame();
        assertThat(byChannel.dimensions()).containsExactly("channel");
        assertThat(byChannel.filters()).containsKey("area");
        assertThat(then(byChannel, "再按品类").frame().dimensions())
                .containsExactly("channel", "category");
        assertThat(then(byChannel, "华南各省份呢").frame().dimensions()).containsExactly("province");
        assertThat(then(byChannel, "去掉大区筛选").frame().filters()).isEmpty();
        assertThat(then(byChannel, "不按渠道拆分").frame().dimensions()).isEmpty();
        assertThat(then(byChannel, "看本月").frame().range()).isEqualTo("this_month");
    }

    @Test
    void comparisonsRankingsAndTrendsCanBeAddedAndTakenAway() {
        QuestionFrame base = ask("上周各渠道GMV");
        QuestionFrame wow = then(base, "看环比").frame();
        assertThat(wow.compare()).isEqualTo("wow");
        assertThat(then(wow, "不对比").frame().compare()).isNull();
        assertThat(then(wow, "按渠道看呢").frame().compare()).isEqualTo("wow");
        QuestionFrame top = then(base, "前2").frame();
        assertThat(top.top()).isEqualTo(2);
        assertThat(then(top, "那华南呢").frame().top()).isEqualTo(2);
        assertThat(then(top, "不排名").frame().top()).isNull();
        QuestionFrame trend = then(base, "看近8周趋势").frame();
        assertThat(trend.range()).isEqualTo("last_n_weeks");
        assertThat(trend.n()).isEqualTo(8);
        assertThat(trend.grain()).isEqualTo("week");
        assertThat(then(trend, "只看直播").frame().grain()).isEqualTo("week");
    }

    /** 换时间后，环比跟着换成新时间的上一期。 */
    @Test
    void rollingPeriodsCompareWithThePeriodBefore() {
        assertThat(ask("近30天GMV环比").compare()).isEqualTo("pop");
        assertThat(ask("最近两周GMV涨了多少").compare()).isEqualTo("pop");
        assertThat(ask("近3个月GMV环比").compare()).isEqualTo("pop");
        assertThat(ask("近30天GMV同比").compare()).isEqualTo("yoy");
        assertThat(ask("近30天GMV周环比").compare()).isEqualTo("wow");
        assertThat(ask("近一周GMV环比").compare()).isEqualTo("wow");
        assertThat(ask("近30日环比的GMV").compare()).isEqualTo("pop");
        assertThat(then(ask("上周GMV环比"), "近30天呢").frame().compare()).isEqualTo("pop");
        assertThat(then(ask("近30天GMV环比"), "上周呢").frame().compare()).isEqualTo("wow");
        assertThat(then(ask("近30天GMV"), "看环比").frame().compare()).isEqualTo("pop");
        assertThat(FrameText.conditions(ask("近30天GMV周环比"), model))
                .extracting(FrameText.Condition::label)
                .containsExactly("GMV", "近30天", "周环比");
    }

    @Test
    void aCompleteQuestionStartsOver() {
        QuestionFrame byArea = ask("上周各大区GMV");
        ParseOutcome.Understood fresh = then(byArea, "本月订单数");
        assertThat(fresh.followUp()).isNull();
        assertThat(fresh.frame().dimensions()).isEmpty();
        // Verified questions only match questions on their own.
        String verified = model.verifiedQueries().iterator().next().question();
        assertThat(then(byArea, verified).source()).startsWith("verified:");
    }

    @ParameterizedTest
    @ValueSource(strings = {"那华南呢", "换成订单数", "去掉大区筛选", "只看直播", "上周呢", "华南"})
    void followUpsAreRecognized(String message) {
        assertThat(then(ask("上周各大区GMV"), message).followUp()).isNotNull();
    }

    @Test
    void conditionsTakeThemselvesAway() {
        QuestionFrame f = then(ask("上周华东各渠道GMV环比"), "前3").frame();
        List<FrameText.Condition> chips = FrameText.conditions(f, model);
        assertThat(chips)
                .extracting(FrameText.Condition::label)
                .containsExactly("GMV", "上周", "大区：华东", "按渠道拆分", "环比", "前3名");
        for (FrameText.Condition c : chips) {
            String remove = c.remove();
            if (remove == null) {
                assertThat(c.kind()).isIn("metric", "time");
                continue;
            }
            List<String> after =
                    FrameText.conditions(then(f, remove).frame(), model).stream()
                            .map(FrameText.Condition::label)
                            .toList();
            assertThat(after).as(remove).doesNotContain(c.label()).hasSize(chips.size() - 1);
        }
        QuestionFrame trend = ask("近7天支付转化率日趋势");
        assertThat(FrameText.conditions(trend, model))
                .extracting(FrameText.Condition::label)
                .containsExactly("支付转化率", "近7天", "日趋势");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上周各大区GMV",
                "上周华东各省份的GMV前3名",
                "近8周GMV周趋势",
                "本月订单数环比",
                "去年GMV同比",
                "上周直播渠道GMV和订单数",
                "近3个月退款金额月趋势",
                "昨天各渠道订单数后2名",
                "昨天GMV周环比",
                "昨天GMV月环比",
                "近30天GMV环比",
                "近30天GMV周环比",
                "近30天GMV日环比",
                "近30天各省份GMV环比下降超过5%",
                "近30天各省份GMV周环比下降超过5%",
                "近1周GMV环比"
            })
    void standaloneQuestionsReadBackTheSame(String question) {
        QuestionFrame f = ask(question);
        String standalone = FrameText.standalone(f, model);
        assertThat(ask(standalone).toMap()).as(standalone).isEqualTo(f.toMap());
    }

    @Test
    void followUpsStandAloneToo() {
        QuestionFrame south = then(ask("上周各大区GMV"), "那华南呢").frame();
        assertThat(FrameText.standalone(south, model)).isEqualTo("上周华南的GMV");
        assertThat(FrameText.range("last_n_days", 7)).isEqualTo("近7天");
        assertThat(FrameText.range("custom", null)).isEqualTo("custom");
        assertThat(FrameText.range(null, null)).isNull();
        assertThat(FrameText.standalone(ask("GMV"), model)).isEqualTo("GMV");
    }

    @Test
    void framesSurviveStorage() {
        QuestionFrame f = ask("上周华东各渠道GMV前3");
        assertThat(QuestionFrame.fromMap(f.toMap())).isEqualTo(f.withUnderstood(List.of()));
        // As read back from JSON: numbers may be longs or doubles.
        Map<String, Object> json = new java.util.LinkedHashMap<>(f.toMap());
        json.put("top", 3L);
        assertThat(QuestionFrame.fromMap(json)).isEqualTo(f.withUnderstood(List.of()));
        assertThat(QuestionFrame.fromMap(null)).isNull();
        assertThat(QuestionFrame.fromMap(Map.of("x", 1))).isNull();
        assertThat(QuestionFrame.fromMap(Map.of("metrics", List.of("gmv"))).dimensions()).isEmpty();
    }

    @Test
    void writtenQueriesBecomeFrames() {
        QuestionFrame f = ask("上周华东各渠道GMV环比前3");
        QuestionFrame back = QuestionFrame.fromQuery(f.toQuery(), List.of("x"));
        assertThat(back.toMap()).isEqualTo(f.toMap());
        QuestionFrame two = ask("上周华东、华南直播的GMV");
        assertThat(QuestionFrame.fromQuery(two.toQuery(), List.of()).filters())
                .isEqualTo(two.filters());
        SemanticQuery bare =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        null,
                        List.of(SemanticQuery.MetricRef.of("gmv")),
                        List.of(),
                        List.of(),
                        null,
                        null,
                        null,
                        List.of(new SemanticQuery.OrderBy("channel", true)),
                        5,
                        null);
        QuestionFrame plain = QuestionFrame.fromQuery(bare, List.of());
        assertThat(plain.top()).isNull();
        assertThat(plain.range()).isNull();
    }

    @Test
    void suggestionsAreAnswerableFollowUps() {
        Suggestions s = new Suggestions(parser);
        QuestionFrame byArea = ask("上周各大区GMV");
        assertThat(s.forAnswer(byArea, model, sam, f -> answerable(f, sam)))
                .containsExactly("按省份拆开", "看近8周趋势", "看环比");
        QuestionFrame south = then(byArea, "那华南呢").frame();
        assertThat(s.forAnswer(south, model, sam, f -> answerable(f, sam)))
                .containsExactly("华南各省份呢", "按渠道拆开", "看近8周趋势")
                .doesNotContain("按省份拆开");
        assertThat(s.forAnswer(south, model, sam, f -> false)).isEmpty();
        QuestionFrame trend = ask("近8周GMV趋势");
        assertThat(s.forAnswer(trend, model, sam, f -> true)).containsExactly("按大区拆开");
    }

    /** 另外两份数据都有「品类」、GMV 的数据没有时，推荐「按品类拆开」会解析失败，但不能连累答案。 */
    @Test
    void aSuggestionThatCannotBeReadIsLeftOut() {
        Dimension category = model.dimension("category").orElseThrow();
        List<Dimension> dims = new ArrayList<>();
        dims.add(category);
        dims.add(
                new Dimension(
                        "other_category",
                        category.name(),
                        List.of(),
                        category.domain(),
                        category.type(),
                        null,
                        List.of()));
        model.dimensions().stream().filter(d -> !d.key().equals("category")).forEach(dims::add);
        SemanticModel shared = model.toBuilder().dimensions(dims).build();
        QuestionFrame gmv = ask("上周GMV");
        assertThatThrownBy(() -> parser.parse("按品类拆开", shared, sam, new Turn(gmv, null)))
                .isInstanceOf(BiException.class);
        assertThat(new Suggestions(parser).forAnswer(gmv, shared, sam, f -> answerable(f, sam)))
                .containsExactly("按大区拆开", "看近8周趋势", "看环比");
    }

    @Test
    void rankedPeriodsCarryOver() {
        QuestionFrame high = then(ask("11月每天的GMV"), "最高的是哪一天").frame();
        assertThat(high.toQuery().orderBy())
                .containsExactly(new SemanticQuery.OrderBy("gmv", true));
        assertThat(high.top()).isNull();
        assertThat(QuestionFrame.fromMap(high.toMap()).toQuery()).isEqualTo(high.toQuery());
        assertThat(QuestionFrame.fromQuery(high.toQuery(), List.of()).toQuery())
                .isEqualTo(high.toQuery());
        assertThat(then(high, "最低的呢").frame().toQuery().orderBy())
                .containsExactly(new SemanticQuery.OrderBy("gmv", false));
        assertThat(then(high, "那10月呢").frame().toQuery().orderBy()).hasSize(1);
        assertThat(then(high, "换成订单数").frame().toQuery().orderBy())
                .containsExactly(new SemanticQuery.OrderBy("order_cnt", true));
        for (String back : List.of("不排名", "看趋势", "按省份拆开")) {
            assertThat(then(high, back).frame().toQuery().orderBy()).as(back).isEmpty();
        }
        assertThat(then(ask("11月GMV"), "哪天最高呢").frame().grain()).isEqualTo("day");
        assertThat(then(ask("11月每天的GMV前5名"), "最低的呢").frame().top()).isEqualTo(5);
    }

    private boolean answerable(QuestionFrame f, Scope scope) {
        try {
            F.queries.compile(f.toQuery(), model, scope);
            return true;
        } catch (BiException e) {
            return false;
        }
    }

    @Test
    void clarificationsSayWhatToChooseAndKeepTheContext() {
        List<Metric> metrics = new ArrayList<>();
        model.metrics()
                .forEach(m -> metrics.add(m.key().equals("order_cnt") ? m.withSynonym("转化率") : m));
        List<Dimension> dims = new ArrayList<>();
        model.dimensions()
                .forEach(d ->
                        dims.add(d.key().equals("channel") ? d.withValueAlias("直播", "华东") : d));
        SemanticModel twisted = model.toBuilder().metrics(metrics).dimensions(dims).build();

        ParseOutcome o = parser.parse("上周转化率", twisted, sam);
        assertThat(o).isInstanceOf(ParseOutcome.Clarify.class);
        ParseOutcome.Clarify metric = (ParseOutcome.Clarify) o;
        assertThat(metric.kind()).isEqualTo("replace");
        assertThat(metric.options())
                .extracting(ParseOutcome.Clarify.Option::label)
                .containsExactlyInAnyOrder("支付转化率", "订单数");
        assertThat(metric.questions("上周转化率")).contains("上周支付转化率");

        QuestionFrame byChannel = understood(parser.parse("上周各渠道GMV", twisted, sam)).frame();
        ParseOutcome value = parser.parse("那华东呢", twisted, sam, new Turn(byChannel, null));
        assertThat(value).isInstanceOf(ParseOutcome.Clarify.class);
        ParseOutcome.Clarify which = (ParseOutcome.Clarify) value;
        assertThat(which.kind()).isEqualTo("value");
        assertThat(which.questions("那华东呢")).contains("那大区华东呢");
        Turn.Choice area = new Turn.Choice("value", "华东", "area", "大区");
        ParseOutcome.Understood chosen =
                understood(parser.parse("那华东呢", twisted, sam, new Turn(byChannel, area)));
        assertThat(chosen.frame().filters()).isEqualTo(Map.of("area", List.of("华东")));
        assertThat(chosen.frame().dimensions()).containsExactly("channel");
        assertThat(chosen.followUp()).isNotNull();

        ParseOutcome.Clarify none = (ParseOutcome.Clarify) parser.parse("上周卖得怎么样", model, sam);
        assertThat(none.kind()).isEqualTo("append");
        assertThat(none.questions(none.text())).contains("上周卖得怎么样的GMV");
        assertThat(Turn.rewrite("x", null)).isEqualTo("x");
        assertThat(Turn.rewrite("x", new Turn.Choice("other", "x", "y", "y"))).isEqualTo("x");
        assertThat(Turn.rewrite("x", new Turn.Choice("replace", "z", "y", "y"))).isEqualTo("x");
        assertThat(Turn.rewrite("x", new Turn.Choice("value", "z", "y", "y"))).isEqualTo("x");
    }

    @Test
    void modelCannotReplaceThePreviousMetricOrDropExplicitTime() {
        LlmQuestionParser llm =
                new LlmQuestionParser(
                        (system, user) ->
                                "{\"version\":\"semq/v1\",\"metrics\":[{\"metric\":\"order_cnt\"}],\"time\":{\"range\":\"this_month\"}}",
                        F.queries,
                        parser);
        QuestionFrame byArea = ask("上周各大区GMV");
        ParseOutcome.Understood south =
                understood(llm.parse("那华南呢", model, sam, new Turn(byArea, null)));
        assertThat(south.source()).isEqualTo("rule");
        assertThat(south.frame().metrics()).containsExactly("gmv");
        ParseOutcome.Understood fresh =
                understood(llm.parse("本月订单数", model, sam, new Turn(byArea, null)));
        assertThat(fresh.source()).isEqualTo("model");
        assertThat(fresh.frame().range()).isEqualTo("this_month");
        var missingTime =
                new LlmQuestionParser(
                        (sys, q) -> "{\"version\":\"semq/v1\",\"metrics\":[\"order_cnt\"]}",
                        F.queries,
                        parser);
        var safe = understood(missingTime.parse("本月订单数", model, sam, Turn.NEW));
        assertThat(safe.source()).isEqualTo("rule");
        assertThat(safe.frame().range()).isEqualTo("this_month");
        assertThat(fresh.frame().understood()).first().isEqualTo("由模型解析为语义查询");
        assertThat(understood(llm.parse("本月订单数", model, sam, Turn.NEW)).source())
                .isEqualTo("model");
        assertThat(
                        llm.parse(
                                "上周卖得怎么样",
                                model,
                                sam,
                                new Turn(null, new Turn.Choice("append", "上周卖得怎么样", "GMV", "GMV"))))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    // ------------------------------------------------------------------ in a conversation

    private List<SessionEvent> turn(String sid, String message, AgentService.Ask how) {
        long before = F.events.after(sid, 0).size();
        F.agent.ask(sid, message, sam, how);
        return F.events.after(sid, before);
    }

    private static Map<String, Object> answer(List<SessionEvent> events) {
        return events.stream()
                .filter(e -> e.type().equals(EventType.ANSWER))
                .reduce((a, b) -> b)
                .orElseThrow()
                .payload();
    }

    @ParameterizedTest
    @CsvSource({
        "昨天GMV周环比, wow, 2026-12-14, 2026-12-07",
        "12月14日GMV周环比, wow, 2026-12-14, 2026-12-07",
        "昨天GMV月环比, mom, 2026-12-14, 2026-11-14",
        "12月14日GMV月环比, mom, 2026-12-14, 2026-11-14",
        "11月30日GMV月环比, mom, 2026-11-30, 2026-10-30"
    })
    void singleDayComparison(String question, String kind, LocalDate day, LocalDate previous) {
        String sid = F.agent.createSession(sam, "单日对比").id();
        var reply = answer(turn(sid, question, AgentService.Ask.PLAIN));
        assertSingleDayComparison(reply, kind, day, previous);
    }

    @ParameterizedTest
    @CsvSource({
        "12月截至昨天GMV, mom, 2026-11-01, 2026-11-14",
        "本月截至昨天GMV, mom, 2026-11-01, 2026-11-14",
        "本周截至昨天GMV, wow, 2026-12-07, 2026-12-07",
        "12月1日至12月14日GMV, pop, 2026-11-17, 2026-11-30"
    })
    void comparisonAfterCutoff(String question, String kind, LocalDate start, LocalDate end) {
        String sid = F.agent.createSession(sam, "截止日追问").id();
        answer(turn(sid, question, AgentService.Ask.PLAIN));
        var reply = answer(turn(sid, "看环比", AgentService.Ask.PLAIN));
        var result = (QueryResult) reply.get("result");
        assertThat(result.lineage().resolvedTime().compare())
                .containsEntry(kind, new ResolvedTime.Period(start, end));
    }

    @Test
    void comparisonFollowUpKeepsYesterday() {
        String sid = F.agent.createSession(sam, "追问对比").id();
        answer(turn(sid, "本月GMV", AgentService.Ask.PLAIN));
        answer(turn(sid, "昨天呢", AgentService.Ask.PLAIN));
        var reply = answer(turn(sid, "周环比呢", AgentService.Ask.PLAIN));
        assertSingleDayComparison(
                reply, "wow", LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 7));
        assertThat(ask((String) reply.get("standalone")).toQuery()).isEqualTo(reply.get("query"));
    }

    private static void assertSingleDayComparison(
            Map<String, Object> reply, String kind, LocalDate day, LocalDate previous) {
        var result = (QueryResult) reply.get("result");
        var time = result.lineage().resolvedTime();
        assertThat(time.period()).isEqualTo(new ResolvedTime.Period(day, day));
        assertThat(time.compare())
                .isEqualTo(Map.of(kind, new ResolvedTime.Period(previous, previous)));
    }

    @Test
    void answersCarryTheirContextChipsAndSuggestions() {
        String sid = F.agent.createSession(sam, "问数").id();
        Map<String, Object> first = answer(turn(sid, "上周各大区GMV", AgentService.Ask.PLAIN));
        assertThat(first)
                .containsKeys("frame", "conditions", "suggestions")
                .doesNotContainKey("followUp");
        assertThat(first.get("standalone")).isEqualTo("上周按大区的GMV");
        Map<String, Object> south = answer(turn(sid, "那华南呢", AgentService.Ask.PLAIN));
        assertThat(south.get("standalone")).isEqualTo("上周华南的GMV");
        assertThat(south).containsKey("followUp");
        // Asked fresh, the same words have no metric and need a clarification.
        List<SessionEvent> fresh = turn(sid, "那华南呢", new AgentService.Ask(true, null));
        assertThat(fresh.get(0).payload()).containsEntry("fresh", true);
        SessionEvent clarify =
                fresh.stream()
                        .filter(e -> e.type().equals(EventType.CLARIFICATION))
                        .findFirst()
                        .orElseThrow();
        assertThat(clarify.payload())
                .containsEntry("kind", "append")
                .containsEntry("original", "那华南呢");
        // Picking an option asks again with the choice written in.
        List<SessionEvent> picked =
                turn(
                        sid,
                        "那华南呢",
                        new AgentService.Ask(
                                true, new Turn.Choice("append", "那华南呢", "订单数", "订单数")));
        assertThat(picked.get(0).payload()).containsEntry("choice", "订单数");
        assertThat(answer(picked).get("standalone")).isEqualTo("华南的订单数");
    }
}
