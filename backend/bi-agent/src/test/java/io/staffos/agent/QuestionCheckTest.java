package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.event.EventType;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.QueryRequirements;
import io.staffos.agent.nlq.QuestionCheck;
import io.staffos.agent.nlq.QuestionCheck.Mode;
import io.staffos.agent.nlq.QuestionCheck.Result;
import io.staffos.agent.nlq.SpokenQuery;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.SemanticModel;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QuestionCheckTest {
    private static final Scope SAM = DemoModel.steward("sam");
    private static final AgentFixture F = new AgentFixture();
    private static final SemanticModel MODEL =
            F.semantics.update(b -> {
                BusinessMeasuresTest.add(
                        b, "allocated", "分配时长", "分钟", "visit_user_cnt", AggFunction.SUM);
                BusinessMeasuresTest.add(
                        b, "consumed", "使用时长", "分钟", "pay_user_cnt", AggFunction.SUM);
                BusinessMeasuresTest.add(
                        b, "amount", "养护成本", "元", "refund_amount", AggFunction.SUM);
                return b;
            });
    private static final String PAIRS = "大区为华东且渠道为直播或者大区为华南且渠道为搜索";
    private static final String TAIL = "，按渠道看养护成本，只留合计超过1万元的渠道，取最高5个";

    private static ParseOutcome.Understood read(String text) {
        return SpokenQuery.read(
                text, MODEL, MODEL.dataset("ds_trade").orElseThrow(), SAM, F.queries);
    }

    private static SemanticQuery withFilter(SemanticQuery q, FilterNode filter) {
        return new SemanticQuery(
                q.version(),
                q.dataset(),
                q.metrics(),
                q.derived(),
                q.dimensions(),
                filter,
                q.having(),
                q.time(),
                q.orderBy(),
                q.limit(),
                q.options());
    }

    @Test
    void evaluatesPairThenAggregateThenRank() {
        var text = "2026年11月" + PAIRS + TAIL;
        var q = read(text).query();
        assertThat(QueryRequirements.problem(text, q, MODEL)).isNull();
        assertThat(q.time().range().start()).hasToString("2026-11-01");
        assertThat(q.filters().or()).hasSize(2);
        assertThat(q.having().op()).isEqualTo("gt");
        assertThat((BigDecimal) q.having().value()).isEqualByComparingTo("10000");
        assertThat(q.orderBy()).containsExactly(new SemanticQuery.OrderBy("amount", true));
        assertThat(q.limit()).isEqualTo(5);
        F.queries.execute(q, SAM);
        var adjacent = read("上月华东直播和华南搜索" + TAIL).query();
        assertThat(adjacent.filters()).isEqualTo(q.filters());
        assertThat(QuestionCheck.inspect(F.queries, text, MODEL, SAM, null, q))
                .isEqualTo(Result.CONSISTENT);
        var crossed = read("上月大区为华东且渠道为搜索或者大区为华南且渠道为直播" + TAIL).query();
        assertThat(QuestionCheck.inspect(F.queries, text, MODEL, SAM, null, crossed))
                .isEqualTo(Result.PAIR);
        var independent =
                FilterNode.and(
                        List.of(
                                FilterNode.leaf("area", "in", List.of("华东", "华南")),
                                FilterNode.leaf("channel", "in", List.of("直播", "搜索"))));
        assertThat(
                        QuestionCheck.inspect(
                                F.queries, text, MODEL, SAM, null, withFilter(q, independent)))
                .isEqualTo(Result.PAIR);
    }

    @Test
    void typedClausesRetainMeaningAcrossPunctuationAndShortEndings() {
        var explicit = read("上周大区是华东且渠道是直播，或者大区是华南且渠道是搜索，统计养护成本合计");
        assertThat(explicit).isNotNull();
        assertThat(explicit.query().filters())
                .isEqualTo(read("上周" + PAIRS + "，养护成本合计").query().filters());
        for (var test : List.of("支付金额为空", "支付金额等于0元", "每笔支付金额超过17元", "单条支付金额至少17元")) {
            for (var tail : List.of("共有多少元", "是多少")) {
                String text = "昨天" + test + "的养护成本" + tail;
                var outcome = read(text);
                assertThat(outcome).as(text).isNotNull();
                var q = outcome.query();
                assertThat(q.filters().field()).isEqualTo("pay_amount");
                assertThat(q.having()).isNull();
                assertThat(q.metrics()).containsExactly(SemanticQuery.MetricRef.of("amount"));
                assertThat(QueryRequirements.problem(text, q, MODEL)).as(text).isNull();
            }
        }
        var text = "上周按渠道分组，使用时长是分配时长的百分之几";
        var rate = read(text).query();
        assertThat(rate.dimensions()).containsExactly(SemanticQuery.DimensionRef.of("channel"));
        assertThat(rate.derived().getFirst().expr()).isEqualTo("ratio(consumed, allocated)");
        assertThat(QuestionCheck.inspect(F.queries, text, MODEL, SAM, null, rate))
                .isEqualTo(Result.CONSISTENT);
        assertThat(
                        QuestionCheck.inspect(
                                F.queries,
                                text,
                                MODEL,
                                SAM,
                                null,
                                read("上周按渠道分组，分配时长是使用时长的百分之几").query()))
                .isEqualTo(Result.DENOMINATOR);
        assertThat(read("上周按渠道分组，使用时长是养护成本的百分之几")).isNull();
    }

    @Test
    void preservesSameScopeInNumeratorAndDenominator() {
        String text = "上个月渠道不为搜索，按大区计算使用时长占分配时长的比例";
        var q = read(text).query();
        assertThat(q.filters()).isEqualTo(FilterNode.leaf("channel", "ne", "搜索"));
        assertThat(q.derived().getFirst().expr()).isEqualTo("ratio(consumed, allocated)");
        assertThat(QuestionCheck.inspect(F.queries, text, MODEL, SAM, null, q))
                .isEqualTo(Result.CONSISTENT);
        assertThat(
                        QuestionCheck.inspect(
                                F.queries,
                                text,
                                MODEL,
                                SAM,
                                null,
                                withFilter(q, FilterNode.leaf("channel", "eq", "搜索"))))
                .isEqualTo(Result.NEGATION);
        var backwards = read("上个月渠道不为搜索，按大区计算分配时长占使用时长的比例").query();
        assertThat(QuestionCheck.inspect(F.queries, text, MODEL, SAM, null, backwards))
                .isEqualTo(Result.DENOMINATOR);
        F.queries.execute(q, SAM);
    }

    @Test
    void neverExecutesMutuallyExclusiveSelectionsAndKeepsValidBranches() {
        var base = read("上月按渠道看养护成本").query();
        var only = FilterNode.leaf("area", "eq", "华东");
        var except = FilterNode.leaf("area", "ne", "华东");
        var both = withFilter(base, FilterNode.and(List.of(only, except)));
        assertThat(QueryRequirements.problem("上月只看华东但排除华东的养护成本", both, MODEL)).contains("矛盾");
        assertThat(QuestionCheck.inspect(F.queries, "上月养护成本", MODEL, SAM, null, both))
                .isEqualTo(Result.CONFLICT);
        var either = FilterNode.or(List.of(only, except));
        assertThat(
                        QuestionCheck.inspect(
                                F.queries, "上月养护成本", MODEL, SAM, null, withFilter(base, either)))
                .isNotEqualTo(Result.CONFLICT);
        var allowed = FilterNode.leaf("area", "in", List.of("华东", "华南"));
        var cut = FilterNode.leaf("area", "not_in", List.of("华东", "华南"));
        assertThat(
                        QuestionCheck.inspect(
                                F.queries,
                                "查合计",
                                MODEL,
                                SAM,
                                null,
                                withFilter(base, FilterNode.and(List.of(allowed, except)))))
                .isNotEqualTo(Result.CONFLICT);
        assertThat(
                        QuestionCheck.inspect(
                                F.queries,
                                "查合计",
                                MODEL,
                                SAM,
                                null,
                                withFilter(base, FilterNode.and(List.of(allowed, cut)))))
                .isEqualTo(Result.CONFLICT);
        var session = F.agent.createSession(SAM, "筛选检查").id();
        F.agent.ask(session, "昨天只看搜索但又不包括搜索的养护成本是多少", SAM);
        assertThat(F.events.after(session, 0))
                .extracting(e -> e.type())
                .doesNotContain(EventType.ANSWER);
    }

    @Test
    void preservesTrailingGroupsAndChangesOnlyTheSortDirection() {
        var grouped = read("昨天不含直播的养护成本按大区分组").query();
        assertThat(grouped.filters()).isEqualTo(FilterNode.leaf("channel", "ne", "直播"));
        assertThat(grouped.dimensions()).containsExactly(SemanticQuery.DimensionRef.of("area"));
        var base = read("昨天按渠道看养护成本从高到低排序").query();
        assertThat(base.orderBy().getFirst().desc()).isTrue();
        var session = F.agent.createSession(SAM, "方向修改").id();
        var prior =
                F.events.append(
                        session,
                        EventType.ANSWER,
                        Map.of("query", base, "result", F.queries.execute(base, SAM)));
        F.agent.ask(session, "改为升序", SAM);
        var answer =
                F.events.after(session, prior.seq()).stream()
                        .filter(e -> e.type().equals(EventType.ANSWER))
                        .findFirst()
                        .orElseThrow();
        var q = (SemanticQuery) answer.payload().get("query");
        assertThat(q.orderBy())
                .containsExactly(
                        new SemanticQuery.OrderBy(base.orderBy().getFirst().field(), false));
        assertThat(q.limit()).isNull();
        assertThat(q.time()).isEqualTo(base.time());
    }

    @Test
    void calendarChangePreservesTheMeaningOfComparisonThresholds() {
        var base = (ParseOutcome.Understood) F.rules.parse("上周GMV环比下降超过3%的渠道", MODEL, SAM);
        var month = (ParseOutcome.Understood) F.rules.parse("上个月GMV环比下降超过3%的渠道", MODEL, SAM);
        var altered = (ParseOutcome.Understood) F.rules.parse("上个月GMV环比下降超过4%的渠道", MODEL, SAM);
        assertThat(
                        QuestionCheck.inspect(
                                F.queries, "换成上个月", MODEL, SAM, base.query(), month.query()))
                .isEqualTo(Result.CONSISTENT);
        assertThat(
                        QuestionCheck.inspect(
                                F.queries, "换成上个月", MODEL, SAM, base.query(), altered.query()))
                .isEqualTo(Result.CONTINUATION);
    }

    @Test
    void observerAndModeDoNotChangeShadowDecisions() {
        var outcomes = new ArrayList<Result>();
        var q = read("上月渠道为搜索，按大区统计养护成本").query();
        var text = "上月排除搜索，按大区统计养护成本";
        for (Mode mode : Mode.values()) {
            var check = new QuestionCheck(mode, outcomes::add);
            assertThat(check.verify(F.queries, text, MODEL, SAM, null, q) != null)
                    .isEqualTo(mode == Mode.ACTIVE);
        }
        assertThat(outcomes).containsExactly(Result.NEGATION, Result.NEGATION);
        var check =
                new QuestionCheck(
                        Mode.SHADOW,
                        r -> {
                            throw new IllegalStateException();
                        });
        assertThat(check.verify(F.queries, text, MODEL, SAM, null, q) != null).isFalse();
        assertThat(QuestionCheck.inspect(F.queries, "统计金额", MODEL, SAM, null, q))
                .isEqualTo(Result.UNCOVERED);
    }

    @Test
    void preservesPairedTreeAndHavingWhenChangingPeriodAndRemovingLimit() {
        var base = read("上月" + PAIRS + TAIL).query();
        var session = F.agent.createSession(SAM, "修改时间和名次").id();
        var prior =
                F.events.append(
                        session,
                        EventType.ANSWER,
                        Map.of("query", base, "result", F.queries.execute(base, SAM)));
        var outcomes = new ArrayList<Result>();
        F.agent.queryChecks(Mode.ACTIVE, outcomes::add);
        String text = "改成上季度，不限前五";
        F.agent.ask(session, text, SAM);
        var events = F.events.after(session, prior.seq());
        assertThat(events).extracting(e -> e.type()).contains(EventType.ANSWER);
        var next =
                (SemanticQuery)
                        events.stream()
                                .filter(e -> EventType.ANSWER.equals(e.type()))
                                .findFirst()
                                .orElseThrow()
                                .payload()
                                .get("query");
        assertThat(next.filters()).isEqualTo(base.filters());
        assertThat(next.having()).isEqualTo(base.having());
        assertThat(next.orderBy()).isEqualTo(base.orderBy());
        assertThat(next.limit()).isNull();
        assertThat(next.time().range().relative()).isEqualTo("last_quarter");
        assertThat(outcomes).containsExactly(Result.CONSISTENT);
        assertThat(
                        QuestionCheck.inspect(
                                F.queries,
                                text,
                                MODEL,
                                SAM,
                                base,
                                withFilter(next, base.filters().or().getFirst())))
                .isEqualTo(Result.CONTINUATION);
    }

    @Test
    void checksLiveMembersAcrossVisibilityAndMovingWindows() {
        var east = DemoModel.analyst("east", "华东");
        var ds = MODEL.dataset("ds_trade").orElseThrow();
        String text = "最近7天大区为华南，按渠道统计养护成本";
        var q = read(text).query();
        assertThat(q.time().range().start()).hasToString("2026-12-08");
        assertThat(q.time().range().end()).hasToString("2026-12-14");
        assertThat(QuestionCheck.inspect(F.queries, text, MODEL, SAM, null, withFilter(q, null)))
                .isEqualTo(Result.MEMBER);
        assertThat(SpokenQuery.read(text, MODEL, ds, east, F.queries)).isNull();
        assertThat(SpokenQuery.read(text.replace("华南", "华东"), MODEL, ds, east, F.queries))
                .isNotNull();
        var phrase = "上季度渠道不等于搜索的养护成本合计";
        var answer = read(phrase).query();
        assertThat(answer.filters()).isEqualTo(FilterNode.leaf("channel", "ne", "搜索"));
        assertThat(
                        QuestionCheck.inspect(
                                F.queries, phrase, MODEL, SAM, null, withFilter(answer, null)))
                .isEqualTo(Result.NEGATION);
        var compact = "上月华东直播和华南搜索" + TAIL;
        assertThat(
                        QuestionCheck.inspect(
                                F.queries,
                                compact,
                                MODEL,
                                SAM,
                                null,
                                withFilter(read(compact).query(), null)))
                .isEqualTo(Result.PAIR);
    }

    @Test
    void rejectsReversedDivisionBeforeFetchingAnAnswer() {
        var reversed = read("上月渠道为搜索，按大区看分配时长除以使用时长");
        var fixture = new AgentFixture((text, model, scope) -> reversed);
        fixture.semantics.update(b -> {
            BusinessMeasuresTest.add(
                    b, "allocated", "分配时长", "分钟", "visit_user_cnt", AggFunction.SUM);
            BusinessMeasuresTest.add(b, "consumed", "使用时长", "分钟", "pay_user_cnt", AggFunction.SUM);
            return b;
        });
        for (var mode : Mode.values()) {
            var results = new ArrayList<Result>();
            fixture.agent.queryChecks(mode, results::add);
            var id = fixture.agent.createSession(SAM, "同问对照").id();
            fixture.agent.ask(id, "上月渠道为搜索，按大区看使用时长除以分配时长", SAM);
            var replies = fixture.events.after(id, 0).stream().map(e -> e.type()).toList();
            if (mode == Mode.ACTIVE) {
                assertThat(replies)
                        .contains(EventType.CLARIFICATION)
                        .doesNotContain(EventType.ANSWER);
            } else {
                assertThat(replies).contains(EventType.ANSWER);
            }
            if (mode != Mode.OFF) {
                assertThat(results).containsExactly(Result.DENOMINATOR);
            }
        }
    }

    @Test
    void retainsComparisonWhileChangingActualDatesAndAllowsOtherConjuncts() {
        var q = read("上月渠道不为搜索，按大区统计养护成本").query();
        var term = FilterNode.leaf("area", "eq", "华东");
        var more = withFilter(q, FilterNode.and(List.of(term, q.filters())));
        assertThat(QuestionCheck.inspect(F.queries, "上月渠道不为搜索，华东养护成本合计", MODEL, SAM, null, more))
                .isEqualTo(Result.CONSISTENT);
        var alternative = withFilter(q, FilterNode.or(List.of(term, q.filters())));
        assertThat(
                        QuestionCheck.inspect(
                                F.queries, "上月渠道不为搜索，华东养护成本合计", MODEL, SAM, null, alternative))
                .isEqualTo(Result.NEGATION);
        assertThat(QuestionCheck.inspect(F.queries, "改看上周", MODEL, SAM, q, q))
                .isEqualTo(Result.CONTINUATION);
        var before = withPeriod(q, "last_month", List.of("yoy"));
        var valid = withPeriod(q, "last_week", List.of("yoy"));
        assertThat(QuestionCheck.inspect(F.queries, "改看上周", MODEL, SAM, before, valid))
                .isEqualTo(Result.CONSISTENT);
        assertThat(
                        QuestionCheck.inspect(
                                F.queries,
                                "改看上周",
                                MODEL,
                                SAM,
                                before,
                                withPeriod(q, "last_week", List.of())))
                .isEqualTo(Result.CONTINUATION);
    }

    private static SemanticQuery withPeriod(
            SemanticQuery q, String range, List<String> comparisons) {
        var time =
                new io.staffos.query.protocol.TimeSpec(
                        "dt",
                        "day",
                        io.staffos.query.protocol.TimeSpec.TimeRange.relative(range, null),
                        comparisons,
                        "Asia/Shanghai",
                        "natural");
        return new SemanticQuery(
                q.version(),
                q.dataset(),
                q.metrics(),
                q.derived(),
                q.dimensions(),
                q.filters(),
                q.having(),
                time,
                q.orderBy(),
                q.limit(),
                q.options());
    }

    private static SemanticModel shortCodes() {
        var area =
                MODEL.dimension("area")
                        .orElseThrow()
                        .withValueAlias("华东", "东")
                        .withValueAlias("华南", "南");
        var channel =
                MODEL.dimension("channel")
                        .orElseThrow()
                        .withValueAlias("直播", "播")
                        .withValueAlias("搜索", "搜");
        return MODEL.toBuilder().putDimension(area).putDimension(channel).build();
    }

    @Test
    void retainsSingleCharacterCodesOnlyWhenBothPairsAreVerified() {
        var model = shortCodes();
        var ds = model.dataset("ds_trade").orElseThrow();
        var expected = read("上月" + PAIRS + TAIL).query().filters();
        for (String text :
                List.of("上月东播与南搜的养护成本合计", "上月东播和南搜，养护成本总和", "上月华东播与南搜索合计养护成本", "上月东播与南搜" + TAIL)) {
            var reply = SpokenQuery.read(text, model, ds, SAM, F.queries);
            assertThat(reply).as(text).isNotNull();
            assertThat(reply.query().filters()).as(text).isEqualTo(expected);
            assertThat(QueryRequirements.problem(text, reply.query(), model)).isNull();
            F.queries.execute(reply.query(), SAM);
        }
        var limited = DemoModel.analyst("east", "华东");
        assertThat(SpokenQuery.read("上月东播与南搜的养护成本合计", model, ds, limited, F.queries)).isNull();
        for (String text :
                List.of(
                        "上月排除东播与南搜的养护成本合计",
                        "上月东播与不含南搜的养护成本合计",
                        "上月东播与南未知的养护成本合计",
                        "上月东播与东播的养护成本合计")) {
            assertThat(SpokenQuery.read(text, model, ds, SAM, F.queries)).as(text).isNull();
        }
    }

    @Test
    void rejectsAlternativeSplitsAndAmbiguousAliases() {
        var model = shortCodes();
        var ds = model.dataset("ds_trade").orElseThrow();
        var area = model.dimension("area").orElseThrow();
        var channel = model.dimension("channel").orElseThrow();
        var named = model.toBuilder().putDimension(channel.withValueAlias("直播", "和声")).build();
        var reading = SpokenQuery.read("上月华南的搜索和华东的和声，养护成本合计", named, ds, SAM, F.queries);
        assertThat(reading).isNotNull();
        assertThat(reading.query().filters().or()).hasSize(2);
        var ambiguous =
                model.toBuilder()
                        .putDimension(area.withValueAlias("华东", "东站"))
                        .putDimension(channel.withValueAlias("搜索", "站播"))
                        .build();
        assertThat(SpokenQuery.read("上月东站播与南搜的养护成本合计", ambiguous, ds, SAM, F.queries)).isNull();
        var shadowed = model.toBuilder().putDimension(area.withValueAlias("华南", "东")).build();
        assertThat(SpokenQuery.read("上月东播与南搜的养护成本合计", shadowed, ds, SAM, F.queries)).isNull();
        var whole = model.toBuilder().putDimension(area.withValueAlias("华东", "东播")).build();
        assertThat(SpokenQuery.read("上月东播与南搜的养护成本合计", whole, ds, SAM, F.queries)).isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上周渠道为未核实名，按大区看分配时长",
                "上周渠道为直播，按大区看分配时长占养护成本的比例",
                "上周渠道为直播，按大区看使用时长，只留合计超过1万元的大区",
                "昨天渠道为搜索且大区为华东或者大区为华南，按大区看养护成本",
                "上月大区为华东，按渠道看养护成本，只留单笔超过1万元的渠道，取最高5个"
            })
    void neverDropsIncompleteEvidence(String text) {
        assertThat(read(text)).isNull();
    }
}
