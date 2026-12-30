package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.LlmQuestionParser;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QuestionFrame;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.agent.route.Intent;
import io.staffos.agent.route.IntentRouter;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.VerifiedQuery;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QuestionParserTest {
    private static final AgentFixture F = new AgentFixture();
    private final RuleBasedQuestionParser parser =
            new RuleBasedQuestionParser(() -> AgentFixture.ANCHOR);
    private final Scope alice = DemoModel.steward("alice");

    private QuestionFrame frame(String q) {
        ParseOutcome o = parser.parse(q, F.semantics.current(), alice);
        assertThat(o).isInstanceOf(ParseOutcome.Understood.class);
        return ((ParseOutcome.Understood) o).frame();
    }

    @ParameterizedTest
    @CsvSource({
        "为什么上周华东GMV下滑了, ANALYSIS",
        "生成上周经营周报, REPORT",
        "上周报纸的发行量, QUERY",
        "统计上月报刊收入, QUERY",
        "生成报刊的经营周报, REPORT",
        "上周各渠道GMV, QUERY",
        "本月支付转化率是多少, QUERY",
    })
    void routesByIntent(String message, Intent intent) {
        assertThat(new IntentRouter(F.skills).route(message)).isEqualTo(intent);
    }

    @Test
    void singleMonthTrendRespectsExplicitGranularity() {
        assertThat(frame("最近一个月的GMV趋势").grain()).isEqualTo("day");
        assertThat(frame("近1个月按周看GMV趋势").grain()).isEqualTo("week");
        assertThat(frame("近3个月的GMV趋势").grain()).isEqualTo("month");
    }

    @Test
    void repeatedGroupingWordsOutsideMetricNamesAreKept() {
        var model = F.semantics.current();
        var city = rename(model, "province", "城市");
        var changed =
                model.toBuilder()
                        .putDimension(city)
                        .putMetric(model.metric("gmv").orElseThrow().withSynonym("城市客流量"))
                        .build();
        for (String text : List.of("上周城市客流量，按城市拆开", "上周各城市的城市客流量", "按城市看上周城市客流量")) {
            var answer = (ParseOutcome.Understood) parser.parse(text, changed, alice);
            assertThat(answer.frame().dimensions()).as(text).containsExactly("province");
        }
        assertThat(
                        ((ParseOutcome.Understood) parser.parse("上周城市客流量", changed, alice))
                                .frame()
                                .dimensions())
                .isEmpty();
    }

    private static Dimension rename(SemanticModel model, String key, String name) {
        var dim = model.dimension(key).orElseThrow();
        return new Dimension(
                key, name, List.of(), dim.domain(), dim.type(), dim.parent(), dim.values());
    }

    @Test
    void sameNamedDimensionsUseTheCurrentOrInheritedMetric() {
        var base = F.semantics.current();
        var model =
                base.toBuilder()
                        .putDimension(rename(base, "channel", "设备"))
                        .putDimension(rename(base, "category", "设备"))
                        .build();
        var scope = DemoModel.steward("sam");
        for (var item : Map.of("GMV", "channel", "期末库存", "category").entrySet()) {
            var question = "上周" + item.getKey();
            var previous = ((ParseOutcome.Understood) parser.parse(question, model, scope)).frame();
            var next =
                    (ParseOutcome.Understood)
                            parser.parse("按设备拆开", model, scope, new Turn(previous, null));
            assertThat(next.frame().dimensions()).containsExactly(item.getValue());
            var direct = (ParseOutcome.Understood) parser.parse(question + "，按设备拆开", model, scope);
            assertThat(direct.frame().dimensions()).containsExactly(item.getValue());
            var limited =
                    DatasetLimits.limitTo(model, model.datasetsOf(previous.metrics().getFirst()));
            assertThat(
                            ((ParseOutcome.Understood)
                                            parser.parse(
                                                    "按设备拆开",
                                                    limited,
                                                    scope,
                                                    new Turn(previous, null)))
                                    .frame()
                                    .dimensions())
                    .containsExactly(item.getValue());
        }
    }

    @Test
    void ambiguousDimensionsOnOneSourceRequireAnExplicitChoice() {
        var base = F.semantics.current();
        var model =
                base.toBuilder()
                        .putDimension(rename(base, "channel", "归属"))
                        .putDimension(rename(base, "province", "归属"))
                        .build();
        String q = "按归属拆开上周GMV";
        var clarification = (ParseOutcome.Clarify) parser.parse(q, model, alice);
        assertThat(clarification.options()).hasSize(2);
        var choice = new Turn.Choice("value", "归属", "province", "省份");
        var chosen =
                (ParseOutcome.Understood) parser.parse(q, model, alice, new Turn(null, choice));
        assertThat(chosen.frame().dimensions()).containsExactly("province");
    }

    @Test
    void modelCannotDropAnExplicitGroupingOrSeeOutOfScopeDimensions() {
        var model = DatasetLimits.limitTo(F.semantics.current(), List.of("ds_trade"));
        assertThat(model.dimension("category")).isEmpty();
        var llm =
                new LlmQuestionParser(
                        (s, u) -> {
                            assertThat(s).doesNotContain("category");
                            return "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"],\"time\":{\"range\":\"last_week\"}}";
                        },
                        F.queries,
                        parser);
        var parsed = (ParseOutcome.Understood) llm.parse("上周GMV，按渠道拆开", model, alice);
        assertThat(parsed.frame().dimensions()).containsExactly("channel");
    }

    @Test
    void verifiedQuestionsUseTheVerifiedQuery() {
        ParseOutcome o = parser.parse("上周各渠道的 GMV？", F.semantics.current(), alice);
        assertThat(((ParseOutcome.Understood) o).source())
                .isEqualTo("verified:vq_channel_gmv_last_week");
    }

    @Test
    void verifiedQuestionsSavedUnderTheFormerProtocolNameStillMatch() {
        var model = F.semantics.current();
        var now = model.verifiedQuery("vq_channel_gmv_last_week").orElseThrow();
        var saved =
                new VerifiedQuery(
                        now.id(),
                        now.question(),
                        now.questionHash(),
                        now.query().replace("semq/v1", "sq/1"),
                        now.metrics(),
                        now.dimensions(),
                        now.verifiedBy(),
                        now.hitCount(),
                        now.lastVerified(),
                        now.status(),
                        now.tenant());
        assertThat(saved.query()).contains("sq/1");
        var former = model.toBuilder().putVerifiedQuery(saved).build();
        var hit = (ParseOutcome.Understood) parser.parse("上周各渠道的 GMV？", former, alice);
        var usual = (ParseOutcome.Understood) parser.parse("上周各渠道的 GMV？", model, alice);
        assertThat(hit.source()).isEqualTo("verified:vq_channel_gmv_last_week");
        assertThat(hit.query()).isEqualTo(usual.query());
    }

    @Test
    void recognizesFiltersGroupsRankingAndTime() {
        QuestionFrame f = frame("上周华东区各省份的成交额前3名");
        assertThat(f.metrics()).containsExactly("gmv");
        assertThat(f.filters()).isEqualTo(Map.of("area", List.of("华东")));
        assertThat(f.dimensions()).containsExactly("province");
        assertThat(f.top()).isEqualTo(3);
        assertThat(f.range()).isEqualTo("last_week");
    }

    @Test
    void recognizesTrendsAndComparisons() {
        QuestionFrame trend = frame("近7天支付转化率趋势");
        assertThat(trend.metrics()).containsExactly("pay_cvr");
        assertThat(trend.range()).isEqualTo("last_n_days");
        assertThat(trend.n()).isEqualTo(7);
        assertThat(trend.grain()).isEqualTo("day");
        assertThat(frame("近十二周GMV走势").n()).isEqualTo(12);
        assertThat(frame("本月GMV环比").compare()).isEqualTo("mom");
        assertThat(frame("上周订单数环比").compare()).isEqualTo("wow");
        assertThat(frame("去年GMV同比").compare()).isEqualTo("yoy");
        assertThat(frame("上周直播渠道的单量").filters()).isEqualTo(Map.of("channel", List.of("直播")));
    }

    @Test
    void asksWhenNoMetricIsRecognized() {
        ParseOutcome o = parser.parse("上周卖得怎么样", F.semantics.current(), alice);
        assertThat(o).isInstanceOf(ParseOutcome.Clarify.class);
        assertThat(((ParseOutcome.Clarify) o).options()).isNotEmpty();
    }

    @Test
    void hiddenMetricsAreNotRecognized() {
        ParseOutcome o = parser.parse("上周库存", F.semantics.current(), DemoModel.analyst("a", "华东"));
        assertThat(o).isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void namedCurrentMonthThroughTodayKeepsItsUnitOnDayOne() {
        var first = new RuleBasedQuestionParser(() -> java.time.LocalDate.of(2027, 1, 1));
        var parsed = first.parse("1月截至今天GMV环比", F.semantics.current(), alice);
        assertThat(parsed).isInstanceOf(ParseOutcome.Understood.class);
        assertThat(((ParseOutcome.Understood) parsed).frame().compare()).isEqualTo("mom");
    }

    @Test
    void cutoffDoesNotAssumeWarehouseLag() {
        for (String q : List.of("截至昨天本月GMV", "12月截至昨天GMV", "2026年12月截至昨天GMV")) {
            var mtd = F.queries.execute(frame(q).toQuery(), alice).lineage().resolvedTime();
            assertThat(mtd.start()).as(q).hasToString("2026-12-01");
            assertThat(mtd.end()).as(q).hasToString("2026-12-14");
        }
        assertThat(frame("12月截至今天GMV").dates().end()).hasToString("2026-12-15");
        assertThat(frame("11月截至昨天GMV").dates().end()).hasToString("2026-11-30");
        var first = new RuleBasedQuestionParser(() -> java.time.LocalDate.of(2027, 1, 1));
        for (String q : List.of("本月截至昨天GMV", "1月截至昨天GMV", "2027年1月截至昨天GMV")) {
            assertThat(first.parse(q, F.semantics.current(), alice))
                    .as(q)
                    .isInstanceOf(ParseOutcome.Clarify.class);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "本月截至昨天GMV月环比,mom,2026-11-01,2026-11-14",
        "12月截至昨天GMV环比,mom,2026-11-01,2026-11-14",
        "截至昨日2026年12月GMV同比,yoy,2025-12-01,2025-12-14",
        "截至昨日本月GMV环比,mom,2026-11-01,2026-11-14",
        "本周截至昨天GMV周环比,wow,2026-12-07,2026-12-07",
        "本星期截止到昨天GMV环比,wow,2026-12-07,2026-12-07",
        "本月截至昨天GMV同比,yoy,2025-12-01,2025-12-14",
        "本周截至昨天GMV月环比,mom,2026-11-14,2026-11-14",
        "GMV从12月1日到12月14日环比,pop,2026-11-17,2026-11-30",
        "12月1日至12月14日GMV环比,pop,2026-11-17,2026-11-30"
    })
    void cutoffPreservesComparison(String question, String kind, String start, String end) {
        var f = frame(question);
        assertThat(f.compare()).isEqualTo(kind);
        var baseline = F.queries.compile(f.toQuery(), alice).resolvedTime().compare().get(kind);
        assertThat(baseline.start()).hasToString(start);
        assertThat(baseline.end()).hasToString(end);
        var replay = frame(io.staffos.agent.nlq.FrameText.standalone(f, F.semantics.current()));
        assertThat(replay.compare()).isEqualTo(kind);
        assertThat(replay.dates()).isEqualTo(f.dates());
    }

    @Test
    void onlySnapshotMetricsMayAssumeALatestDay() {
        assertThat(frame("最新期末库存").metrics()).containsExactly("stock_qty");
        assertThat(parser.parse("最新销售额", F.semantics.current(), alice))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @ParameterizedTest
    @CsvSource({"日环比,dod", "周环比,wow", "月环比,mom", "同比,yoy"})
    void namedComparisonDoesNotAssumeAWeek(String words, String kind) {
        var f = frame("GMV" + words);
        assertThat(f.compare()).isEqualTo(kind);
        assertThat(f.range()).isNull();
        assertThat(
                        frame(io.staffos.agent.nlq.FrameText.standalone(f, F.semantics.current()))
                                .compare())
                .isEqualTo(kind);
    }

    @Test
    void modelMustNotChooseTheTimeRangeOrChangeTimeSemantics() {
        var model = F.semantics.current();
        for (String time :
                List.of(
                        "'range':'last_week'",
                        "'range':{'relative':'last_n_days','n':30}",
                        "'range':{'start':'2026-01-01','end':'2026-01-31'}",
                        "'range':'last_month','calendar':'fiscal'",
                        "'range':'last_month','timezone':'UTC'",
                        "'range':'last_month','field':'dt'",
                        "'range':'last_month','grain':'week'",
                        "'range':'last_month','compare':['wow','yoy']")) {
            var answer =
                    ("{'version':'semq/v1','metrics':['gmv'],'time':{" + time + "}}")
                            .replace('\'', '"');
            var llm = new LlmQuestionParser((s, u) -> answer, F.queries, parser);
            for (String q : List.of("GMV是多少", "上个月GMV")) {
                var original = frame(q);
                var parsed = (ParseOutcome.Understood) llm.parse(q, model, alice);
                assertThat(parsed.source()).as(q + time).isEqualTo("rule");
                assertThat(parsed.frame().toQuery().time()).isEqualTo(original.toQuery().time());
            }
        }
    }

    @Test
    void modelCannotAddTimeWhenInferringAnUnknownMeasure() {
        var llm =
                new LlmQuestionParser(
                        (s, u) ->
                                "{\"version\":\"semq/v1\",\"metrics\":[\"refund_amount\"],\"time\":{\"range\":\"last_week\"}}",
                        F.queries,
                        parser);
        assertThat(llm.parse("退了多少钱", F.semantics.current(), alice))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void modelCannotChangeTimeBasedOnlyOnCharactersInFieldNames() {
        var model = F.semantics.current();
        var turn = new Turn(frame("上周华东GMV"), null);
        for (String change : List.of("换成昨天", "改为上月", "改为日趋势", "同比")) {
            var llm =
                    new LlmQuestionParser(
                            (s, u) -> "{\"change\":\"" + change + "\"}", F.queries, parser);
            for (String q : List.of("那按渠道拆开", "那上个月各渠道呢", "看上月占比")) {
                var expected = parser.parse(q, model, alice, turn);
                assertThat(llm.parse(q, model, alice, turn)).as(q + change).isEqualTo(expected);
            }
        }
    }

    @Test
    void missingHistoryRangeCannotBecomeTheDefaultPeriod() {
        for (String word : List.of("全部历史", "有记录以来", "不限日期", "历史累计")) {
            assertThat(parser.parse(word + "的GMV", F.semantics.current(alice), alice))
                    .as(word)
                    .isInstanceOf(ParseOutcome.Clarify.class);
        }
    }

    @Test
    void modelOutputIsCheckedRepairedOrDiscarded() {
        AtomicInteger calls = new AtomicInteger();
        LlmQuestionParser repaired =
                new LlmQuestionParser(
                        (system, user) ->
                                calls.incrementAndGet() == 1
                                        ? "```json {\"version\":\"semq/v1\",\"metrics\":[\"gmvv\"]}"
                                                + " ```"
                                        : "{\"version\":\"semq/v1\",\"metrics\":[\"refund_amount\"],\"time\":{\"range\":\"last_month\"}}",
                        F.queries,
                        parser);
        ParseOutcome o = repaired.parse("上个月退了多少钱", F.semantics.current(), alice);
        assertThat(((ParseOutcome.Understood) o).source()).isEqualTo("model");
        assertThat(((ParseOutcome.Understood) o).query().metrics().get(0).metric())
                .isEqualTo("refund_amount");
        assertThat(calls).hasValue(2);

        LlmQuestionParser broken =
                new LlmQuestionParser((s, u) -> "SELECT * FROM fct_trade_di", F.queries, parser);
        ParseOutcome fallback = broken.parse("上周GMV", F.semantics.current(), alice);
        assertThat(((ParseOutcome.Understood) fallback).source()).isEqualTo("rule");
    }

    @Test
    void modelPromptListsOnlyWhatTheUserCanSee() {
        java.util.concurrent.atomic.AtomicReference<String> prompt =
                new java.util.concurrent.atomic.AtomicReference<>();
        new LlmQuestionParser(
                        (system, user) -> {
                            prompt.set(system);
                            return "{}";
                        },
                        F.queries,
                        parser)
                .parse("上周退款情况", F.semantics.current(), DemoModel.analyst("a", "华东"));
        assertThat(prompt.get())
                .contains("gmv：GMV")
                .contains("channel：渠道")
                .doesNotContain("stock_qty")
                .doesNotContain("{{");
    }

    @ParameterizedTest
    @CsvSource({
        "上周各大区GMV, 不按大区拆分, 按大区拆分",
        "上周GMV环比, 不对比, 看环比",
        "上周GMV, 除了直播呢, 按渠道拆开",
        "上周按渠道的订单数, 取消渠道拆分, 按渠道拆开"
    })
    void modelCannotRestoreRemovedConditions(String before, String q, String change) {
        var model = F.semantics.current();
        var turn = new Turn(frame(before), null);
        var llm =
                new LlmQuestionParser(
                        (s, u) -> "{\"change\":\"" + change + "\"}", F.queries, parser);
        var expected = (ParseOutcome.Understood) parser.parse(q, model, alice, turn);
        var actual = (ParseOutcome.Understood) llm.parse(q, model, alice, turn);
        assertThat(actual.frame()).isEqualTo(expected.frame());
    }

    @Test
    void modelCannotGuessMeasureOrComparisonPeriod() {
        var llm =
                new LlmQuestionParser(
                        (s, u) ->
                                "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"],\"dimensions\":[\"province\"],\"time\":{\"range\":\"last_week\",\"compare\":\"wow\"},\"having\":{\"field\":\"gmv_wow\",\"op\":\"lt\",\"value\":-0.1}}",
                        F.queries,
                        parser);
        for (String q : List.of("上周销售表现如何", "上周卖得怎么样", "上周GMV下降超过10%的省份", "上周GMV波动超过10%的省份")) {
            assertThat(llm.parse(q, F.semantics.current(), alice))
                    .as(q)
                    .isInstanceOf(ParseOutcome.Clarify.class);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "12月截至昨天GMV, 2026-12-01, this_month, mom, 2026-11-01, 2026-11-14",
        "本周截至昨天GMV, 2026-12-14, this_week, wow, 2026-12-07, 2026-12-07",
        "12月1日至12月14日GMV, 2026-12-01, , pop, 2026-11-17, 2026-11-30"
    })
    void acceptedModelDatesRetainTheUsersComparisonPeriod(
            String question, String start, String cutoff, String kind, String from, String to) {
        var model = F.semantics.current();
        String query =
                """
                {"version":"semq/v1","metrics":["gmv"],"time":{"range":{"start":"%s","end":"2026-12-14"}}}
                """
                        .formatted(start);
        var llm = new LlmQuestionParser((system, input) -> query, F.queries, parser);
        var first = (ParseOutcome.Understood) llm.parse(question, model, alice);
        assertThat(first.source()).isEqualTo("model");
        var saved = QuestionFrame.fromMap(first.frame().toMap());
        assertThat(saved.extra().cutoffPeriod()).isEqualTo(cutoff);
        var next =
                (ParseOutcome.Understood) parser.parse("看环比", model, alice, new Turn(saved, null));
        assertThat(next.frame().compare()).isEqualTo(kind);
        var dates =
                F.queries.compile(next.query(), model, alice).resolvedTime().compare().get(kind);
        assertThat(dates.start()).hasToString(from);
        assertThat(dates.end()).hasToString(to);
    }

    @Test
    void completedMeasureKeepsCutoffOnlyWhenTheDatesMatch() {
        var model = F.semantics.current();
        String question = "本月截至昨天退了多少钱";
        String query =
                """
                {"version":"semq/v1","metrics":["refund_amount"],"time":{"range":{"start":"2026-12-01","end":"2026-12-14"}}}
                """;
        var llm = new LlmQuestionParser((system, input) -> query, F.queries, parser);
        var accepted = (ParseOutcome.Understood) llm.parse(question, model, alice);
        assertThat(accepted.source()).isEqualTo("model");
        assertThat(accepted.frame().extra().cutoffPeriod()).isEqualTo("this_month");
        var different =
                new LlmQuestionParser(
                        (system, input) -> query.replace("12-14", "12-15"), F.queries, parser);
        assertThat(different.parse(question, model, alice))
                .isInstanceOf(ParseOutcome.Clarify.class);
    }

    @Test
    void contextualChangeKeepsFiltersAndTime() {
        var model = F.semantics.current();
        var previous = frame("上周华东GMV");
        var turn = new Turn(previous, null);
        var parserWithModel =
                new LlmQuestionParser(
                        (system, user) -> {
                            assertThat(user)
                                    .contains("gmv", "last_week", "华东")
                                    .doesNotContain("SELECT");
                            return "{\"change\":\"按渠道拆开\"}";
                        },
                        F.queries,
                        parser);
        var u = (ParseOutcome.Understood) parserWithModel.parse("它的流量来源分别怎样", model, alice, turn);
        assertThat(u.source()).isEqualTo("model");
        assertThat(u.frame().dimensions()).contains("channel");
        assertThat(u.frame().filters()).isEqualTo(previous.filters());
        assertThat(u.frame().range()).isEqualTo("last_week");
        assertThat(u.followUp()).isNotNull();
        var malicious =
                new LlmQuestionParser((s, q) -> "{\"change\":\"去掉大区筛选，换成订单数\"}", F.queries, parser);
        var fallback = (ParseOutcome.Understood) malicious.parse("那按渠道拆开", model, alice, turn);
        assertThat(fallback.frame().filters()).isEqualTo(previous.filters());
        assertThat(fallback.frame().metrics()).isEqualTo(previous.metrics());
        var offline =
                new LlmQuestionParser(
                        (s, q) -> {
                            throw new IllegalStateException("离线");
                        },
                        F.queries,
                        parser);
        assertThat(((ParseOutcome.Understood) offline.parse("上周GMV", model, alice)).source())
                .isEqualTo("rule");
        var both = frame("上周GMV和订单数");
        var later =
                (ParseOutcome.Understood)
                        offline.parse("后者按渠道拆开", model, alice, new Turn(both, null));
        assertThat(later.frame().metrics()).containsExactly(both.metrics().getLast());
        assertThat(later.frame().range()).isEqualTo("last_week");
    }

    @Test
    void totalMustNotBeSplitByDayOrArea() {
        for (String extra : List.of(",\"dimensions\":[\"area\"]", "")) {
            var response =
                    "{\"version\":\"semq/v1\",\"metrics\":[\"gmv\"],\"filters\":{\"field\":\"area\",\"op\":\"eq\",\"value\":\"华东\"},\"time\":{\"range\":\"last_week\""
                            + (extra.isEmpty() ? ",\"grain\":\"day\"" : "")
                            + "}"
                            + extra
                            + "}";
            var llm = new LlmQuestionParser((s, q) -> response, F.queries, parser);
            var result =
                    (ParseOutcome.Understood) llm.parse("上周华东GMV是多少", F.semantics.current(), alice);
            assertThat(result.source()).isEqualTo("rule");
            assertThat(result.frame().grain()).isNull();
            assertThat(result.frame().dimensions()).isEmpty();
        }
    }

    @Test
    void followUpAlreadyCompleteSkipsRedundantModelCall() {
        var model = F.semantics.current();
        var previous = frame("上周各渠道GMV");
        var turn = new Turn(previous, null);
        AtomicInteger calls = new AtomicInteger();
        var llm =
                new LlmQuestionParser(
                        (system, user) -> {
                            calls.incrementAndGet();
                            return "{}";
                        },
                        F.queries,
                        parser);
        var result = (ParseOutcome.Understood) llm.parse("看环比", model, alice, turn);
        assertThat(result.frame().compare()).isEqualTo("wow");
        assertThat(result.frame().dimensions()).containsExactly("channel");
        assertThat(calls).hasValue(0);
    }
}
